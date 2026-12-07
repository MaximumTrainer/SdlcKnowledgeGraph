package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalDecision
import com.repodatagraph.domain.model.ProposalListQuery
import com.repodatagraph.domain.model.ProposalPage
import com.repodatagraph.domain.model.ProposalSubmission

/**
 * The review queue (#74, ADR-0025): a fact proposed by whoever may propose it, and decided by a
 * person. The link engine's candidates (#28) are read and decided through it as CANDIDATE_LINK
 * proposals.
 */
interface ProposalUseCase {
    /** Validates [submission] as a direct write would be, and queues it, or lands it where auto-accept applies. */
    fun propose(submission: ProposalSubmission): Proposal

    fun list(query: ProposalListQuery): ProposalPage

    fun get(id: String): Proposal

    /** Writes the proposed fact as the decider's own word and records the decision. */
    fun accept(id: String): ProposalDecision

    /** Records the rejection and its reason, a tombstone against the same fact for the configured TTL. */
    fun reject(
        id: String,
        reason: String?,
    ): Proposal
}
