package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.rest.dto.ProposalListResponse
import com.repodatagraph.adapter.`in`.rest.dto.ProposalRequest
import com.repodatagraph.adapter.`in`.rest.dto.ProposalResponse
import com.repodatagraph.adapter.`in`.rest.dto.RejectionRequest
import com.repodatagraph.domain.model.ProposalListQuery
import com.repodatagraph.domain.port.`in`.ProposalUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/**
 * The review queue (#74, ADR-0025): an agent proposes a fact, and a person accepts or rejects it.
 *
 * A proposal is refused for exactly the reasons the direct write of its fact would be, with the same
 * bodies, so an agent handles a refused proposal as it handles a refused write. An agent may propose
 * and may never decide (agents.rego, `agents.review`).
 */
@RestController
@RequestMapping("/api/v1/proposals")
@Tag(name = "Proposals", description = "Facts proposed by agents, for a person to accept or reject")
class ProposalController(
    private val proposals: ProposalUseCase,
) {
    @PostMapping
    @Operation(
        summary = "Propose a node or relationship for review",
        description =
            "Validated as the direct write would be (400 and 404 with the same bodies), then queued pending. 409 when a " +
                "pending proposal of the same fact exists, the graph already holds it, or a curator rejected it inside the " +
                "rejection TTL; `force=true` with evidence the rejection did not weigh reopens it.",
    )
    fun propose(
        @RequestBody request: ProposalRequest,
        @RequestParam(required = false, defaultValue = "false") force: Boolean,
    ): ResponseEntity<ProposalResponse> {
        val proposal = proposals.propose(request.toSubmission(force))
        return ResponseEntity.created(URI.create("/api/v1/proposals/${proposal.id}")).body(ProposalResponse.of(proposal))
    }

    @GetMapping
    @Operation(
        summary = "The queue, in the order proposals were made",
        description =
            "Filtered by status, by the type proposed, and by proposer (its id, or kind:id). type=CANDIDATE_LINK reads the " +
                "link engine's candidates. Only proposals about types the caller may read are listed.",
    )
    fun list(
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) proposedBy: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
    ): ProposalListResponse =
        ProposalListResponse.of(
            proposals.list(ProposalListQuery(status, type, proposedBy, cursor, limit ?: ProposalListQuery.DEFAULT_LIMIT)),
        )

    @GetMapping("/{id}")
    @Operation(summary = "One proposal")
    fun get(
        @PathVariable id: String,
    ): ProposalResponse = ProposalResponse.of(proposals.get(id))

    @PostMapping("/{id}/accept")
    @Operation(
        summary = "Accept a proposal, writing its fact as the decider's own word",
        description = "409 when it is decided already, or the graph can no longer take it, such as an end deleted since.",
    )
    fun accept(
        @PathVariable id: String,
    ): ProposalResponse = ProposalResponse.of(proposals.accept(id))

    @PostMapping("/{id}/reject")
    @Operation(
        summary = "Reject a proposal, with a reason",
        description = "The rejection holds against the same fact for the rejection TTL, and its reason is what the proposer is told.",
    )
    fun reject(
        @PathVariable id: String,
        @RequestBody(required = false) request: RejectionRequest?,
    ): ProposalResponse = ProposalResponse.of(proposals.reject(id, request?.reason))
}
