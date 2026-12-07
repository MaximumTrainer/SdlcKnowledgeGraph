package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.policy.Subject

/** Reading the change feed (#76, FR2-FR4, FR7), always as a subject the policy judges. */
interface ChangeFeedUseCase {
    fun head(): ChangeLogHead

    /**
     * A page of events after the query's start, filtered by the reader's filters and then by the
     * policy as [subject].
     *
     * @throws com.repodatagraph.domain.exception.CursorExpiredException when the cursor is older than the log
     */
    fun page(
        subject: Subject,
        query: ChangeQuery,
    ): ChangePage

    /**
     * The sequence a stream starts after: the cursor, the event before the first at or after `since`,
     * or the head when it names neither.
     *
     * @throws com.repodatagraph.domain.exception.CursorExpiredException when the cursor is older than the log
     */
    fun resume(query: ChangeQuery): Long
}
