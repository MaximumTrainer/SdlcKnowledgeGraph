package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.rest.dto.ConsultedRequest
import com.repodatagraph.adapter.`in`.rest.dto.DecisionRequest
import com.repodatagraph.adapter.`in`.rest.dto.DecisionResponse
import com.repodatagraph.adapter.`in`.rest.dto.FinishRequest
import com.repodatagraph.adapter.`in`.rest.dto.RunListResponse
import com.repodatagraph.adapter.`in`.rest.dto.RunRequest
import com.repodatagraph.adapter.`in`.rest.dto.RunResponse
import com.repodatagraph.domain.model.RunListQuery
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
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
 * The agent decision ledger (#78, ADR-0026): an agent or a service starts a run, records the decisions
 * it makes in it with the facts they cite, and finishes it. Only the key that started a run writes to
 * it, and only while it runs. A person may read the ledger and may not record in it (`agents.ledger`).
 */
@RestController
@RequestMapping("/api/v1/agent-runs")
@Tag(name = "Agent runs", description = "What agents did, why, on what evidence, and what came of it")
class AgentRunController(
    private val ledger: AgentLedgerUseCase,
) {
    @PostMapping
    @Operation(
        summary = "Start a run",
        description =
            "Only an agent or a service starts a run, and it owns it. Send the run's id as X-Sdlc-Run-Id on " +
                "/graphql/agent and /mcp and what those queries answer is recorded as consulted.",
    )
    fun start(
        @RequestBody request: RunRequest,
    ): ResponseEntity<RunResponse> {
        val run = ledger.start(request.toStart())
        return ResponseEntity.created(URI.create("/api/v1/agent-runs/${run.id}")).body(RunResponse.of(run))
    }

    @PostMapping("/{id}/decisions")
    @Operation(
        summary = "Record a decision in a run",
        description =
            "Each citation is stamped with the cited node's confidence and observation time as they stand. " +
                "cites \"auto\" cites what the run consulted. 404 names every target or citation the graph does not hold. " +
                "The answer's trailer goes in the commit or pull request the decision leads to.",
    )
    fun decide(
        @PathVariable id: String,
        @RequestBody request: DecisionRequest,
    ): ResponseEntity<DecisionResponse> {
        val decision = ledger.decide(id, request.toSubmission())
        return ResponseEntity
            .created(URI.create("/api/v1/agent-runs/$id/decisions/${decision.id}"))
            .body(DecisionResponse.of(decision))
    }

    @PostMapping("/{id}/finish")
    @Operation(summary = "Finish a run, once", description = "409 when it is finished already.")
    fun finish(
        @PathVariable id: String,
        @RequestBody request: FinishRequest,
    ): RunResponse = RunResponse.of(ledger.finish(id, request.status))

    @PostMapping("/{id}/consulted")
    @Operation(summary = "Record node ids a query elsewhere answered as consulted by the run")
    fun consulted(
        @PathVariable id: String,
        @RequestBody request: ConsultedRequest,
    ): ResponseEntity<Void> {
        ledger.consulted(id, request.nodeIds.orEmpty(), request.query)
        return ResponseEntity.noContent().build()
    }

    @GetMapping
    @Operation(summary = "The runs, newest first, filtered by agent, status and start")
    fun runs(
        @RequestParam(required = false) agentId: String?,
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) since: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
    ): RunListResponse = RunListResponse.of(ledger.runs(RunListQuery(agentId, status, since, cursor, limit ?: RunListQuery.DEFAULT_LIMIT)))

    @GetMapping("/{id}")
    @Operation(
        summary = "One run with its decisions, their citations and their outcomes",
        description = "A citation of a type the reader may not see is left out.",
    )
    fun run(
        @PathVariable id: String,
    ): RunResponse = RunResponse.of(ledger.run(id))
}
