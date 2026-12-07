package com.repodatagraph.adapter.`in`.rest.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.repodatagraph.domain.model.AppliedFact
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalDecision
import com.repodatagraph.domain.model.ProposalPage
import com.repodatagraph.domain.model.ProposalSubmission
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

/** The fact a proposal asserts, as submitted and as answered. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProposalPayloadDto(
    @field:Schema(description = "The node or relationship type proposed", example = "DEPENDS_ON")
    val type: String? = null,
    @field:Schema(description = "Its properties, as the node or edge API takes them")
    val props: Map<String, Any?>? = null,
    @field:Schema(description = "A relationship's from end, Type:key", example = "Repository:github.com/acme/payments")
    val fromId: String? = null,
    @field:Schema(description = "A relationship's to end, Type:key", example = "Repository:github.com/acme/shared-lib")
    val toId: String? = null,
    @field:Schema(description = "Answered only: whether accepting it creates the fact or updates one held", example = "create")
    val op: String? = null,
)

/** A proposal as an agent submits it (#74). */
data class ProposalRequest(
    @field:Schema(description = "node or edge", example = "edge")
    val kind: String? = null,
    val payload: ProposalPayloadDto? = null,
    @field:Schema(description = "How sure the proposer is, 0 to 0.99: a proposal is never certain", example = "0.9")
    val confidence: Double? = null,
    @field:Schema(description = "Why the proposer believes it", example = "declared in build.gradle.kts line 42")
    val rationale: String? = null,
    @field:Schema(description = "Where it was found: files, lines or links", example = "[\"build.gradle.kts:42\"]")
    val evidence: List<String>? = null,
    @field:Schema(description = "The agent decision this proposal carries out (#78), as record_decision answered it")
    val decisionRef: String? = null,
) {
    fun toSubmission(force: Boolean) =
        ProposalSubmission(
            kind = kind,
            type = payload?.type,
            props = payload?.props.orEmpty(),
            fromId = payload?.fromId,
            toId = payload?.toId,
            confidence = confidence,
            rationale = rationale,
            evidence = evidence.orEmpty(),
            force = force,
            decisionRef = decisionRef,
        )
}

/** A curator's reason for rejecting a proposal. */
data class RejectionRequest(
    @field:Schema(description = "Why it is rejected; the proposer is told if it proposes the same again", example = "vendored")
    val reason: String? = null,
)

/** A proposal's provenance: its proposer's inference at the confidence it gave, sourced to the proposal. */
data class ProposalProvenanceDto(
    val sourceSystem: String,
    val sourceId: String,
    val inferred: Boolean,
    val confidence: Double,
)

/** What the graph lacked when the proposal was made. */
data class ProposalValidationDto(
    val warnings: List<String>,
)

/** The relationship accepting a proposal wrote. */
data class AppliedEdgeDto(
    val type: String,
    val fromId: String,
    val toId: String,
)

/** The fact accepting a proposal wrote: the node's id, or the relationship. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AppliedFactDto(
    val id: String,
    val edge: AppliedEdgeDto?,
) {
    companion object {
        fun of(fact: AppliedFact) = AppliedFactDto(fact.id, fact.edge?.let { AppliedEdgeDto(it.type, it.fromId, it.toId) })
    }
}

/** A proposal as the API answers it (#74, ADR-0025). */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProposalResponse(
    val id: String,
    val status: String,
    val kind: String,
    val payload: ProposalPayloadDto,
    val targetKey: String,
    val proposedBy: String,
    val proposedByKind: String,
    val confidence: Double,
    val rationale: String?,
    val evidence: List<String>,
    val createdAt: Instant,
    val decidedAt: Instant?,
    val decidedBy: String?,
    val reason: String?,
    val supersedes: String?,
    val provenance: ProposalProvenanceDto,
    val validation: ProposalValidationDto,
    @field:Schema(description = "On an acceptance: the fact written")
    val created: AppliedFactDto? = null,
    @field:Schema(description = "The agent decision this proposal carries out (#78)")
    val decisionRef: String? = null,
) {
    companion object {
        fun of(
            proposal: Proposal,
            created: AppliedFact? = null,
        ) = ProposalResponse(
            id = proposal.id,
            status = proposal.status.wireName,
            kind = proposal.kind.wireName,
            payload =
                ProposalPayloadDto(
                    type = proposal.payload.type,
                    props = proposal.payload.props,
                    fromId = proposal.payload.fromId,
                    toId = proposal.payload.toId,
                    op = proposal.payload.op.wireName,
                ),
            targetKey = proposal.targetKey,
            proposedBy = proposal.proposedBy,
            proposedByKind = proposal.proposedByKind,
            confidence = proposal.confidence,
            rationale = proposal.rationale,
            evidence = proposal.evidence,
            createdAt = proposal.createdAt,
            decidedAt = proposal.decidedAt,
            decidedBy = proposal.decidedBy,
            reason = proposal.reason,
            supersedes = proposal.supersedes,
            provenance = ProposalProvenanceDto(proposal.sourceSystem, proposal.id, inferred = true, confidence = proposal.confidence),
            validation = ProposalValidationDto(proposal.warnings),
            created = created?.let(AppliedFactDto::of),
            decisionRef = proposal.decisionRef,
        )

        fun of(decision: ProposalDecision) = of(decision.proposal, decision.created)
    }
}

/** A page of the queue, with the cursor to the next when there is one. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProposalListResponse(
    val items: List<ProposalResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun of(page: ProposalPage) = ProposalListResponse(page.items.map { ProposalResponse.of(it) }, page.nextCursor)
    }
}
