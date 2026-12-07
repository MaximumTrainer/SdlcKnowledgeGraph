package com.repodatagraph.observability

import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQueries
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQuery
import com.repodatagraph.domain.model.EvalRun
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant

/** sdlc_eval_score{type, metric} (#32 FR10): the latest published run's scores, with bounded labels. */
class EvalMetricsTest {
    private val meters = SimpleMeterRegistry()
    private val queries =
        PersistedQueries(listOf(PersistedQuery.of("blastRadius", "query blastRadius { __typename }", "What a change reaches")))
    private val metrics = EvalMetrics(meters, queries)

    private fun run(
        overallF1: Double,
        byType: Map<String, Map<String, Double>>,
    ) = EvalRun(
        id = "run-1",
        runAt = Instant.parse("2026-12-01T10:00:00Z"),
        gitSha = "abc",
        ontologyVersion = "1.15.0",
        policyRevision = "sdlc-authz-1.4.0",
        passed = true,
        overall = mapOf("f1" to overallF1, "recall" to 1.0),
        byType = byType,
        report = "{}",
    )

    private fun gauge(
        type: String,
        metric: String,
    ): Double? =
        meters
            .find("sdlc.eval.score")
            .tag("type", type)
            .tag("metric", metric)
            .gauge()
            ?.value()

    @Test
    fun `each scope's scores are a gauge, overall included`() {
        metrics.refresh(run(0.95, mapOf("blastRadius" to mapOf("recall" to 0.9, "precision" to 1.0))))

        assertEquals(0.95, gauge("overall", "f1"))
        assertEquals(0.9, gauge("blastRadius", "recall"))
        assertEquals(1.0, gauge("blastRadius", "precision"))
    }

    @Test
    fun `a later run replaces the earlier one's values`() {
        metrics.refresh(run(0.95, mapOf("blastRadius" to mapOf("recall" to 0.9))))
        metrics.refresh(run(0.8, mapOf("blastRadius" to mapOf("recall" to 0.7))))

        assertEquals(0.8, gauge("overall", "f1"))
        assertEquals(0.7, gauge("blastRadius", "recall"))
    }

    @Test
    fun `a type that is no persisted query, or a metric the harness does not name, is not exported`() {
        metrics.refresh(run(1.0, mapOf("madeUp" to mapOf("recall" to 0.5), "blastRadius" to mapOf("latencyP95Ms" to 120.0))))

        assertNull(gauge("madeUp", "recall"))
        assertNull(gauge("blastRadius", "latencyP95Ms"))
    }
}
