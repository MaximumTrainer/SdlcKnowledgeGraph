package com.repodatagraph.domain.model

import java.time.Instant

/**
 * One published run of the answer-quality harness (#32 FR8, ADR-0027): when it ran, which build it
 * evaluated, whether it passed, its macro-averaged scores overall and per query type, and the whole
 * report it wrote, which the API serves as it was written.
 *
 * @param overall the run's scores by metric name: precision, recall, f1, weightedRecall, and the edge
 *   metrics where edges were scored
 * @param byType the same per persisted query
 * @param report the report as JSON, `{runAt, gitSha, ontologyVersion, policyRevision, overall, byType, questions, failures}`
 */
data class EvalRun(
    val id: String,
    val runAt: Instant,
    val gitSha: String,
    val ontologyVersion: String,
    val policyRevision: String,
    val passed: Boolean,
    val overall: Map<String, Double>,
    val byType: Map<String, Map<String, Double>>,
    val report: String,
) {
    companion object {
        const val NODE_TYPE = "EvalRun"
    }
}
