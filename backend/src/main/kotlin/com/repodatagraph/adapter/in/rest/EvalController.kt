package com.repodatagraph.adapter.`in`.rest

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.repodatagraph.domain.model.EvalRun
import com.repodatagraph.domain.port.`in`.EvalRunUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The answer-quality harness's published runs (#32 FR8, ADR-0027): the latest report as the harness
 * wrote it, and the history of runs for a trend. Read-only: a run is published by the harness, never
 * over the API. The reports name fixture nodes, not the graph's own, so they are answered to any
 * reader the scopes allow.
 */
@RestController
@RequestMapping("/api/v1/eval")
@Tag(name = "Answer quality", description = "How well the graph answers agents' questions, scored against golden questions")
class EvalController(
    private val runs: EvalRunUseCase,
    private val objectMapper: ObjectMapper,
) {
    @GetMapping("/latest")
    @Operation(
        summary = "The latest published evaluation report",
        description =
            "The report as the harness wrote it: runAt, gitSha, ontologyVersion, policyRevision, passed, overall, byType, " +
                "questions (each with its scores, missing and unexpected nodes and failures) and failures, with the run's id. " +
                "404 when no run has been published.",
    )
    fun latest(): ResponseEntity<JsonNode> {
        val run = runs.latest() ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("no eval run has been published"))
        val report = objectMapper.readTree(run.report) as? ObjectNode ?: objectMapper.createObjectNode()
        return ResponseEntity.ok(report.put("id", run.id))
    }

    @GetMapping("/runs")
    @Operation(
        summary = "The published evaluation runs, newest first",
        description = "Each run's id, when it ran, the build it evaluated, whether it passed and its scores overall and per query type.",
    )
    fun runs(
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<Any> {
        val size = limit?.toIntOrNull() ?: if (limit == null) DEFAULT_LIMIT else null
        if (size == null || size !in 1..MAX_LIMIT) {
            return ResponseEntity.badRequest().body(
                mapOf("errors" to listOf(mapOf("field" to "limit", "message" to "limit must be between 1 and $MAX_LIMIT"))),
            )
        }
        return ResponseEntity.ok(mapOf("items" to runs.runs(size).map(::summary)))
    }

    private fun summary(run: EvalRun): Map<String, Any?> =
        mapOf(
            "id" to run.id,
            "runAt" to run.runAt.toString(),
            "gitSha" to run.gitSha,
            "ontologyVersion" to run.ontologyVersion,
            "policyRevision" to run.policyRevision,
            "passed" to run.passed,
            "overall" to run.overall,
            "byType" to run.byType,
        )

    private fun error(message: String): JsonNode = objectMapper.createObjectNode().put("error", message)

    private companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 100
    }
}
