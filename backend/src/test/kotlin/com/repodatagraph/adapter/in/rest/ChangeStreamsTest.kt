package com.repodatagraph.adapter.`in`.rest

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.repodatagraph.application.changefeed.ChangeFeedSettings
import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.observability.ChangeFeedMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Following the change feed as a stream (#76, FR4): each event sent with its sequence as its id and
 * its op as its name, a heartbeat comment when there is nothing to say, a `reconnect` event at the
 * stream's maximum duration so the client signs in again, and a `lagged` event for a client too far
 * behind, which is then let go rather than held.
 */
class ChangeStreamsTest {
    private val start = Instant.parse("2026-12-01T10:00:00Z")
    private val copilot = Subject("copilot", SubjectKind.AGENT)
    private val mapper = jacksonObjectMapper()
    private val meters = SimpleMeterRegistry()
    private val events = mutableListOf<ChangeEvent>()
    private val clock = MovableClock(start)
    private val settings =
        ChangeFeedSettings(heartbeat = Duration.ofSeconds(15), maxStreamDuration = Duration.ofHours(1), maxLag = 10)

    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId?): Clock = this

        override fun instant(): Instant = now
    }

    private fun event(sequence: Long) =
        ChangeEvent(sequence, start, ChangeOp.NODE_CREATED, "Team", "t$sequence", subjectId = "dan", subjectKind = "user")

    private val feed =
        object : ChangeFeedUseCase {
            val asked = mutableListOf<Pair<Subject, ChangeQuery>>()

            override fun head() = ChangeLogHead(events.maxOfOrNull { it.sequence } ?: 0, 1)

            override fun page(
                subject: Subject,
                query: ChangeQuery,
            ): ChangePage {
                asked += subject to query
                val after = events.filter { it.sequence > (query.cursor ?: 0) }.take(query.limit)
                return ChangePage(after, after.lastOrNull()?.sequence ?: (query.cursor ?: 0), head().latestSequence, 1, 0)
            }

            override fun resume(query: ChangeQuery): Long {
                val cursor = query.cursor ?: return head().latestSequence
                if (cursor < 0) throw CursorExpiredException(cursor, 1)
                return cursor
            }
        }

    private class Sink : StreamSink {
        val sent = mutableListOf<Triple<Long?, String, String>>()
        val comments = mutableListOf<String>()
        var closed = false
        var broken = false

        override fun event(
            id: Long?,
            name: String,
            data: String,
        ) {
            if (broken) throw IOException("the client went away")
            sent += Triple(id, name, data)
        }

        override fun comment(text: String) {
            if (broken) throw IOException("the client went away")
            comments += text
        }

        override fun close() {
            closed = true
        }
    }

    private val streams = ChangeStreams(feed, settings, ChangeFeedMetrics(meters), mapper, clock)

    @Test
    fun `each event after the cursor is sent with its sequence as id and its op as name`() {
        events += listOf(event(1), event(2), event(3))
        val sink = Sink()
        streams.attach(sink, copilot, ChangeQuery(cursor = 1, filters = ChangeFilters(types = setOf("Team"))))

        streams.tick()

        assertEquals(listOf(2L, 3L), sink.sent.map { it.first })
        assertEquals(listOf("node.created", "node.created"), sink.sent.map { it.second })
        assertEquals("t2", mapper.readTree(sink.sent[0].third).path("targetKey").asText())
        val (subject, query) = feed.asked.single()
        assertEquals(copilot, subject)
        assertEquals(1L, query.cursor)
        assertEquals(setOf("Team"), query.filters.types)

        streams.tick()
        assertEquals(2, sink.sent.size, "nothing is sent twice")
    }

    @Test
    fun `a client that names no cursor starts at the head`() {
        events += listOf(event(1), event(2))
        val sink = Sink()
        streams.attach(sink, copilot, ChangeQuery())

        streams.tick()
        assertEquals(0, sink.sent.size)

        events += event(3)
        streams.tick()
        assertEquals(listOf(3L), sink.sent.map { it.first })
    }

    @Test
    fun `a quiet stream sends a heartbeat comment`() {
        val sink = Sink()
        streams.attach(sink, copilot, ChangeQuery())
        val opened = sink.comments.size

        clock.now = start.plusSeconds(14)
        streams.tick()
        assertEquals(opened, sink.comments.size)

        clock.now = start.plusSeconds(15)
        streams.tick()
        assertEquals("heartbeat", sink.comments.last())
    }

    @Test
    fun `at its maximum duration a stream asks the client to reconnect, then ends`() {
        val sink = Sink()
        streams.attach(sink, copilot, ChangeQuery(cursor = 0))
        assertEquals(1, streams.connected())

        clock.now = start.plus(Duration.ofHours(1))
        streams.tick()

        assertEquals("reconnect", sink.sent.single().second)
        assertEquals(0, mapper.readTree(sink.sent.single().third).path("cursor").asLong())
        assertTrue(sink.closed)
        assertEquals(0, streams.connected())
    }

    @Test
    fun `a client further behind than the lag allowed is told so, and let go`() {
        events += (1L..12).map { event(it) }
        val sink = Sink()
        streams.attach(sink, copilot, ChangeQuery(cursor = 1))

        streams.tick()

        assertEquals("lagged", sink.sent.single().second)
        assertEquals(1, mapper.readTree(sink.sent.single().third).path("oldestAvailable").asLong())
        assertTrue(sink.closed)
        assertEquals(0, streams.connected())
    }

    @Test
    fun `a client that went away is dropped`() {
        events += event(1)
        val sink = Sink()
        streams.attach(sink, copilot, ChangeQuery(cursor = 0))
        sink.broken = true

        streams.tick()

        assertEquals(0, streams.connected())
    }

    @Test
    fun `a cursor older than the log refuses the stream before it opens`() {
        assertThrows<CursorExpiredException> { streams.attach(Sink(), copilot, ChangeQuery(cursor = -5)) }
        assertEquals(0, streams.connected())
    }

    @Test
    fun `the connected clients are measured`() {
        streams.attach(Sink(), copilot, ChangeQuery())
        streams.attach(Sink(), copilot, ChangeQuery())

        assertEquals(2.0, meters.get("sdlc.changefeed.stream.clients").gauge().value())
    }
}
