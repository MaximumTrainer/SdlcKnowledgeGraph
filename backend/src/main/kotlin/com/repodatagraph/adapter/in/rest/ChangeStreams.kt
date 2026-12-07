package com.repodatagraph.adapter.`in`.rest

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.application.changefeed.ChangeEventWire
import com.repodatagraph.application.changefeed.ChangeFeedSettings
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.observability.ChangeFeedMetrics
import com.repodatagraph.observability.LogEvents
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** Where a stream's events go: an SSE response, or a test's list. A failure to write means the client left. */
interface StreamSink {
    fun event(
        id: Long?,
        name: String,
        data: String,
    )

    fun comment(text: String)

    fun close()
}

/**
 * The clients following the change feed as Server-Sent Events (#76, FR4), each from its own cursor,
 * read as its own subject and filtered by its own filters.
 *
 * [tick], called on a short interval, brings every client up to date: each new event is sent with its
 * sequence as its id and its op as its name; a quiet stream gets a `heartbeat` comment so proxies keep
 * it open; at [ChangeFeedSettings.maxStreamDuration] a `reconnect` event tells the client to connect
 * again - and so be authorised again - and the stream ends; and a client further than
 * [ChangeFeedSettings.maxLag] behind the head is sent `lagged`, naming where the log begins, and let
 * go rather than held, so one slow reader cannot make the server buffer the log for it. A client
 * whose connection fails is dropped.
 */
@Component
class ChangeStreams(
    private val feed: ChangeFeedUseCase,
    private val settings: ChangeFeedSettings,
    private val metrics: ChangeFeedMetrics,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    private class Client(
        val sink: StreamSink,
        val subject: Subject,
        val query: ChangeQuery,
        var cursor: Long,
        val openedAt: Instant,
        var lastSentAt: Instant,
    )

    private val clients = CopyOnWriteArrayList<Client>()

    /** Opens a stream for [subject] as an SSE response. */
    fun open(
        subject: Subject,
        query: ChangeQuery,
    ): SseEmitter {
        // The emitter outlives the stream's own maximum, which ends it first with a reconnect event.
        val emitter = SseEmitter(settings.maxStreamDuration.plus(EMITTER_GRACE).toMillis())
        val sink = SseSink(emitter)
        val detach = attach(sink, subject, query)
        emitter.onCompletion(detach)
        emitter.onTimeout(detach)
        emitter.onError { detach() }
        return emitter
    }

    /**
     * Starts following the feed into [sink] after the query's start.
     *
     * @return what stops following it, for when the client goes away of its own accord
     * @throws com.repodatagraph.domain.exception.CursorExpiredException before anything is sent
     */
    fun attach(
        sink: StreamSink,
        subject: Subject,
        query: ChangeQuery,
    ): () -> Unit {
        val cursor = feed.resume(query)
        val now = clock.instant()
        val client = Client(sink, subject, query.copy(cursor = null, since = null), cursor, now, now)
        clients += client
        metrics.streamClients(clients.size)
        // Something to read at once, so a client and any proxy between know the stream is open.
        if (!write(client) { it.comment("connected") }) detach(client)
        return { detach(client) }
    }

    /** How many clients are following the feed now. */
    fun connected(): Int = clients.size

    /** Brings every client up to date, as the class describes. */
    fun tick() {
        val now = clock.instant()
        val latest = if (clients.isEmpty()) 0 else feed.head().latestSequence
        clients.forEach { client -> advance(client, now, latest) }
    }

    private fun advance(
        client: Client,
        now: Instant,
        latest: Long,
    ) {
        when {
            !now.isBefore(client.openedAt.plus(settings.maxStreamDuration)) -> end(client, RECONNECT, mapOf("cursor" to client.cursor))
            latest - client.cursor > settings.maxLag -> lagged(client, latest)
            else -> deliver(client, now)
        }
    }

    private fun lagged(
        client: Client,
        latest: Long,
    ) {
        val head = feed.head()
        LogEvents.changefeedStreamLagged(client.subject.id, (latest - client.cursor).toInt())
        end(
            client,
            LAGGED,
            mapOf("oldestAvailable" to head.oldestSequence, "cursor" to client.cursor, "latestSequence" to head.latestSequence),
        )
    }

    private fun deliver(
        client: Client,
        now: Instant,
    ) {
        val page = feed.page(client.subject, client.query.copy(cursor = client.cursor))
        val sent =
            write(client) { sink ->
                page.items.forEach { event ->
                    sink.event(event.sequence, event.op.wireName, objectMapper.writeValueAsString(ChangeEventWire.of(event)))
                }
                if (page.items.isEmpty() && !now.isBefore(client.lastSentAt.plus(settings.heartbeat))) {
                    sink.comment(HEARTBEAT)
                    client.lastSentAt = now
                }
            }
        if (!sent) return detach(client)
        if (page.items.isNotEmpty()) client.lastSentAt = now
        client.cursor = maxOf(client.cursor, page.nextCursor)
    }

    private fun end(
        client: Client,
        name: String,
        data: Map<String, Any?>,
    ) {
        write(client) { it.event(null, name, objectMapper.writeValueAsString(data)) }
        detach(client)
    }

    private fun detach(client: Client) {
        if (clients.remove(client)) {
            runCatching { client.sink.close() }
            metrics.streamClients(clients.size)
        }
    }

    /** Runs [send] against the client's sink; false when the client has gone. */
    private fun write(
        client: Client,
        send: (StreamSink) -> Unit,
    ): Boolean =
        try {
            send(client.sink)
            true
        } catch (
            // An IOException, or the emitter refusing a write after its response completed: either way gone.
            @Suppress("TooGenericExceptionCaught") expected: Exception,
        ) {
            false
        }

    /** A stream's events as an SSE response. */
    private class SseSink(
        private val emitter: SseEmitter,
    ) : StreamSink {
        override fun event(
            id: Long?,
            name: String,
            data: String,
        ) {
            val event = SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON)
            emitter.send(if (id == null) event else event.id(id.toString()))
        }

        override fun comment(text: String) = emitter.send(SseEmitter.event().comment(text))

        override fun close() = emitter.complete()
    }

    private companion object {
        const val HEARTBEAT = "heartbeat"
        const val RECONNECT = "reconnect"
        const val LAGGED = "lagged"
        val EMITTER_GRACE: Duration = Duration.ofMinutes(1)
    }
}
