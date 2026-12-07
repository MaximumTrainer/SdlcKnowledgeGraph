package com.repodatagraph.domain.model

import com.repodatagraph.domain.exception.CursorExpiredException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

/**
 * Where a page of the change feed starts (#76, FR2): after the cursor, which is exclusive; else at
 * the first event at or after `since`; else the last `limit` events. A cursor older than the log is
 * refused rather than quietly moved forward, since a client would then miss what was trimmed.
 */
class ChangeCursorTest {
    private val head = ChangeLogHead(latestSequence = 120, oldestSequence = 100)
    private val nothingSince: (Instant) -> Long? = { null }

    @Test
    fun `a cursor is exclusive - the page starts after it`() {
        assertEquals(110, ChangeCursor.startAfter(ChangeQuery(cursor = 110), head, nothingSince))
    }

    @Test
    fun `the event just before the oldest is still a valid cursor, since nothing after it was trimmed`() {
        assertEquals(99, ChangeCursor.startAfter(ChangeQuery(cursor = 99), head, nothingSince))
    }

    @Test
    fun `a cursor older than that is expired, naming where the log begins`() {
        val expired = assertThrows<CursorExpiredException> { ChangeCursor.startAfter(ChangeQuery(cursor = 50), head, nothingSince) }

        assertEquals(50, expired.cursor)
        assertEquals(100, expired.oldestSequence)
    }

    @Test
    fun `a cursor past the head is not an error - there is simply nothing yet`() {
        assertEquals(130, ChangeCursor.startAfter(ChangeQuery(cursor = 130), head, nothingSince))
    }

    @Test
    fun `without a cursor, since starts at the first event at or after it`() {
        val since = Instant.parse("2026-12-01T00:00:00Z")

        assertEquals(104, ChangeCursor.startAfter(ChangeQuery(since = since), head) { if (it == since) 105 else null })
    }

    @Test
    fun `a since later than every event starts after the head`() {
        assertEquals(120, ChangeCursor.startAfter(ChangeQuery(since = Instant.parse("2027-01-01T00:00:00Z")), head, nothingSince))
    }

    @Test
    fun `with neither, the page is the last limit events, never reaching before the oldest`() {
        assertEquals(110, ChangeCursor.startAfter(ChangeQuery(limit = 10), head, nothingSince))
        assertEquals(99, ChangeCursor.startAfter(ChangeQuery(limit = 100), head, nothingSince))
    }

    @Test
    fun `an empty log starts at zero`() {
        assertEquals(0, ChangeCursor.startAfter(ChangeQuery(), ChangeLogHead(0, 1), nothingSince))
    }
}
