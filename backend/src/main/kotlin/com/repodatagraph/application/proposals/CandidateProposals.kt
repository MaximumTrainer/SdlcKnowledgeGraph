package com.repodatagraph.application.proposals

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.model.AppliedFact
import com.repodatagraph.domain.model.CandidateLink
import com.repodatagraph.domain.model.CandidateQuery
import com.repodatagraph.domain.model.CandidateStatus
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.OwnerLink
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalPayload
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.model.TargetKey
import java.time.Instant
import java.util.Base64

/**
 * The link engine's candidates (#28) read as the queue's CANDIDATE_LINK proposals (#74): each one a
 * relationship the link engine proposes from a cloud resource to the repository that may own it, on
 * the evidence its rule found. They stay where the link engine keeps them and are decided through it,
 * so its tombstones and conflicts hold; only how they are read and named is the queue's.
 */
@Suppress("TooManyFunctions") // The bridge both ways: queries, reads, decisions and the cursor.
object CandidateProposals {
    const val TYPE = "CANDIDATE_LINK"
    const val PREFIX = "link-candidate:"
    const val PROPOSER = "link-engine"
    const val PROPOSER_KIND = "service"
    private const val OWNS_RESOURCE = "OWNS_RESOURCE"
    private const val CONFLICT_WARNING = "another repository is proposed as the owner too"

    fun isCandidate(id: String): Boolean = id.startsWith(PREFIX)

    fun candidateId(id: String): String = id.removePrefix(PREFIX)

    /** Whether a filter on the proposer admits the link engine: by its id, or as `service:link-engine`. */
    fun proposedBy(filter: String?): Boolean = filter == null || filter == PROPOSER || filter == "$PROPOSER_KIND:$PROPOSER"

    /** The candidate statuses a proposal status reads as; a conflict is a pending proposal with a warning. */
    fun statuses(status: ProposalStatus?): Set<CandidateStatus> =
        when (status) {
            null -> CandidateStatus.entries.toSet()
            ProposalStatus.PENDING -> setOf(CandidateStatus.PENDING, CandidateStatus.CONFLICT)
            ProposalStatus.ACCEPTED -> setOf(CandidateStatus.ACCEPTED)
            ProposalStatus.REJECTED -> setOf(CandidateStatus.REJECTED)
            ProposalStatus.SUPERSEDED -> setOf(CandidateStatus.SUPERSEDED)
        }

    fun query(
        status: ProposalStatus?,
        page: Int,
        size: Int,
    ): CandidateQuery = CandidateQuery(statuses = statuses(status), page = page, size = size)

    fun proposal(candidate: CandidateLink): Proposal {
        val from = NodeKey(CLOUD_RESOURCE, candidate.resource.key)
        val to = NodeKey(REPOSITORY, candidate.repository.key)
        return Proposal(
            id = PREFIX + candidate.id,
            kind = ProposalKind.EDGE,
            payload = ProposalPayload(TYPE, mapOf("rule" to candidate.rule), from.id, to.id),
            status = status(candidate.status),
            targetKey = TargetKey.edge(TYPE, from, to),
            proposedBy = PROPOSER,
            proposedByKind = PROPOSER_KIND,
            confidence = candidate.confidence,
            rationale =
                "the ${candidate.rule} rule links ${candidate.resource.name ?: candidate.resource.key} " +
                    "to ${candidate.repository.key}",
            evidence = candidate.evidence.map { (key, value) -> "$key=$value" },
            createdAt = candidate.createdAt ?: Instant.EPOCH,
            decidedAt = candidate.rejectedAt,
            decidedBy = candidate.rejectedBy,
            warnings = if (candidate.status == CandidateStatus.CONFLICT) listOf(CONFLICT_WARNING) else emptyList(),
        )
    }

    /** An accepted candidate, as the link engine answers it: the owner it made. */
    fun accepted(
        id: String,
        owner: OwnerLink,
        decidedBy: String,
        now: Instant,
    ): Proposal {
        val from = NodeKey(CLOUD_RESOURCE, owner.resource.key)
        val to = NodeKey(REPOSITORY, owner.repository.key)
        return Proposal(
            id = id,
            kind = ProposalKind.EDGE,
            payload = ProposalPayload(TYPE, mapOf("rule" to owner.rule), from.id, to.id),
            status = ProposalStatus.ACCEPTED,
            targetKey = TargetKey.edge(TYPE, from, to),
            proposedBy = PROPOSER,
            proposedByKind = PROPOSER_KIND,
            confidence = owner.confidence,
            rationale = null,
            evidence = owner.evidence.map { (key, value) -> "$key=$value" },
            createdAt = now,
            decidedAt = now,
            decidedBy = decidedBy,
        )
    }

    /** What accepting a candidate wrote: the repository's OWNS_RESOURCE to the resource. */
    fun applied(owner: OwnerLink): AppliedFact {
        val repository = NodeKey(REPOSITORY, owner.repository.key)
        val resource = NodeKey(CLOUD_RESOURCE, owner.resource.key)
        return AppliedFact(TargetKey.edge(OWNS_RESOURCE, repository, resource), ChangedEdge(OWNS_RESOURCE, repository.id, resource.id))
    }

    /** A page of candidates is addressed by its number, so the cursor encodes that. */
    fun cursor(page: Int): String = ENCODER.encodeToString("$CURSOR_PREFIX$page".toByteArray())

    fun page(cursor: String?): Int {
        if (cursor == null) return 0
        val text = runCatching { String(Base64.getUrlDecoder().decode(cursor)) }.getOrDefault("")
        return text
            .takeIf { it.startsWith(CURSOR_PREFIX) }
            ?.removePrefix(CURSOR_PREFIX)
            ?.toIntOrNull()
            ?.takeIf { it >= 0 }
            ?: throw InvalidQueryParameterException("cursor", "cursor is not one this API gave")
    }

    private fun status(status: CandidateStatus): ProposalStatus =
        when (status) {
            CandidateStatus.PENDING, CandidateStatus.CONFLICT -> ProposalStatus.PENDING
            CandidateStatus.ACCEPTED -> ProposalStatus.ACCEPTED
            CandidateStatus.REJECTED -> ProposalStatus.REJECTED
            CandidateStatus.SUPERSEDED -> ProposalStatus.SUPERSEDED
        }

    private const val CLOUD_RESOURCE = "CloudResource"
    private const val REPOSITORY = "Repository"
    private const val CURSOR_PREFIX = "candidates|"
    private val ENCODER = Base64.getUrlEncoder().withoutPadding()
}
