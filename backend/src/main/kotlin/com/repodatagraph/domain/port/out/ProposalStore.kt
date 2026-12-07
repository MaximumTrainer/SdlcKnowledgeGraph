package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalCounts
import com.repodatagraph.domain.model.ProposalCursor
import com.repodatagraph.domain.model.ProposalFilter
import java.time.Instant

/** Proposals and their decisions (#74, ADR-0025). */
interface ProposalStore {
    /** Records a new proposal; one that supersedes a rejection marks the rejection superseded and links to it. */
    fun create(proposal: Proposal)

    fun find(id: String): Proposal?

    /** The pending proposal of the fact [targetKey] names, if the queue holds one. */
    fun pendingFor(targetKey: String): Proposal?

    /** The most recently decided rejection of the fact [targetKey] names. */
    fun lastRejectedFor(targetKey: String): Proposal?

    /** Up to [limit] proposals [filter] admits, in creation order, after [after]. */
    fun page(
        filter: ProposalFilter,
        after: ProposalCursor?,
        limit: Int,
    ): List<Proposal>

    /**
     * Records [proposal]'s decision if it is still pending, logging it on the change feed in the same
     * statement; false when it was decided already, and nothing is written.
     */
    fun decide(proposal: Proposal): Boolean

    /** How many proposals are pending, and how many of them were made before [staleBefore]. */
    fun counts(staleBefore: Instant): ProposalCounts
}
