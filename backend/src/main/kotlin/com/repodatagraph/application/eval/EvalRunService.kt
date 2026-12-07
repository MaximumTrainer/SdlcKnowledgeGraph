package com.repodatagraph.application.eval

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.model.EvalRun
import com.repodatagraph.domain.port.`in`.EvalRunUseCase
import com.repodatagraph.domain.port.out.EvalRunStore
import com.repodatagraph.observability.EvalMetrics
import com.repodatagraph.observability.LogEvents
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

/**
 * Keeps and serves the answer-quality harness's runs (#32 FR8, FR10).
 *
 * A run is published by the harness itself when `eval.publish` is set, never over HTTP: the report is
 * the harness's own record of a build, and no caller of the API may write one. Recording a run
 * refreshes the `sdlc_eval_score` gauges from it.
 */
@Service
class EvalRunService(
    private val store: EvalRunStore,
    private val metrics: EvalMetrics,
    private val objectMapper: ObjectMapper,
) : EvalRunUseCase {
    override fun record(report: Map<String, Any?>): EvalRun {
        val run =
            EvalRun(
                id = UUID.randomUUID().toString(),
                runAt = Instant.parse(text(report, "runAt")),
                gitSha = text(report, "gitSha"),
                ontologyVersion = text(report, "ontologyVersion"),
                policyRevision = text(report, "policyRevision"),
                passed = report["passed"] == true,
                overall = scores(report["overall"]),
                byType = (report["byType"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to scores(it.value) },
                report = objectMapper.writeValueAsString(report),
            )
        store.save(run)
        metrics.refresh(run)
        LogEvents.evalRunRecorded(run.id, run.gitSha, run.passed)
        return run
    }

    override fun latest(): EvalRun? = store.latest()

    override fun runs(limit: Int): List<EvalRun> = store.recent(limit)

    private fun text(
        report: Map<String, Any?>,
        field: String,
    ): String = requireNotNull(report[field]?.toString()?.takeIf { it.isNotBlank() }) { "an eval report needs $field" }

    /** A scope's scores by metric; its latency and question count are kept in the report only. */
    private fun scores(value: Any?): Map<String, Double> =
        (value as? Map<*, *>)
            .orEmpty()
            .filterKeys { it.toString() in EvalMetrics.METRICS }
            .entries
            .mapNotNull { (metric, score) -> (score as? Number)?.let { metric.toString() to it.toDouble() } }
            .toMap()
}
