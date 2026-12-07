package com.repodatagraph.observability

import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQueries
import com.repodatagraph.domain.model.EvalRun
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.MultiGauge
import io.micrometer.core.instrument.Tags
import org.springframework.stereotype.Component

/**
 * `sdlc_eval_score{type, metric}` (#32 FR10): the latest published evaluation run's scores, overall
 * (`type="overall"`) and per persisted query, one gauge per metric.
 *
 * Both labels are bounded: `type` is a persisted query's name or `overall`, and `metric` one of the
 * harness's metric names; a type or metric the report names outside those is not exported.
 */
@Component
class EvalMetrics(
    meters: MeterRegistry,
    private val persistedQueries: PersistedQueries,
) {
    private val scores: MultiGauge =
        MultiGauge
            .builder(SCORE)
            .description("The latest published answer-quality run's scores, by query type and metric")
            .register(meters)

    fun refresh(run: EvalRun) {
        val scopes = mapOf(OVERALL to run.overall) + run.byType.filterKeys { persistedQueries.byName(it) != null }
        val rows =
            scopes.flatMap { (type, byMetric) ->
                byMetric
                    .filterKeys { it in METRICS }
                    .map { (metric, value) -> MultiGauge.Row.of(Tags.of(TYPE, type, METRIC, metric), value) }
            }
        scores.register(rows, true)
    }

    companion object {
        const val SCORE = "sdlc.eval.score"
        const val OVERALL = "overall"
        private const val TYPE = "type"
        private const val METRIC = "metric"

        /** The metrics a run is scored on, as the harness names them. */
        val METRICS = setOf("precision", "recall", "f1", "weightedRecall", "edgePrecision", "edgeRecall", "edgeF1")
    }
}
