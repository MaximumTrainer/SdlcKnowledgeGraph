package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeLogHead
import java.time.Instant

/**
 * The change log (#76, FR1): the events every mutation writes in its own transaction, read back in
 * sequence order. Writing them is the stores' job, in the statement that makes the change; this reads
 * and trims.
 */
interface ChangeLog {
    fun head(): ChangeLogHead

    /** Up to [limit] events after [sequence], in sequence order. */
    fun after(
        sequence: Long,
        limit: Int,
    ): List<ChangeEvent>

    /** The sequence of the first event that occurred at or after [instant], or null when none did. */
    fun firstAtOrAfter(instant: Instant): Long?

    /**
     * Removes the events that occurred before [before] (#76, FR10), and moves the oldest sequence past
     * them, so a cursor among them is refused as expired.
     *
     * @return how many were removed
     */
    fun trim(before: Instant): Long
}
