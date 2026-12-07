package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.observability.LogEvents
import java.time.Duration
import java.time.Instant

/**
 * How long the change log keeps an event (#76, FR10), trimmed by the archive job (#33) when it
 * purges. A cursor among the trimmed events is then refused as expired, so a client resyncs.
 */
class ChangeLogRetention(
    private val log: ChangeLog,
    val retention: Duration,
) {
    /** Removes the events older than the retention at [now], and says how many went. */
    fun trim(now: Instant): Long {
        val before = now.minus(retention)
        val removed = log.trim(before)
        if (removed > 0) LogEvents.changefeedTrimmed(removed.toInt(), before)
        return removed
    }
}
