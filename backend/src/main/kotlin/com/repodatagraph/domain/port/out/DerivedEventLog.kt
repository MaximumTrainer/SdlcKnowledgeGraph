package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.DerivedEvent

/**
 * Where derived events (#89, ADR-0024) are logged: the change log itself, which is also the outbox
 * they are derived from. Derivation keeps its position in it - the last sequence it has read - beside
 * the log's counter, so the two are removed together.
 */
interface DerivedEventLog {
    /** The last sequence derivation has read; 0 when it has read nothing, or there is no log. */
    fun derivedThrough(): Long

    /**
     * In one transaction, moves the position from [from] to [through] and logs [events], leaving out
     * any whose id the log already holds.
     *
     * @return how many events were logged; null, with nothing written, when the position was no
     *   longer [from], because another round moved it first or the log was removed
     */
    fun append(
        from: Long,
        through: Long,
        events: List<DerivedEvent>,
    ): Int?
}
