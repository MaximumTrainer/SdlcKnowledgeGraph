package com.repodatagraph.eval

/**
 * The scores last accepted (#32 FR6), as `eval/baseline.json` holds them: overall, per query type
 * and per question, by metric name. Latency is not kept: it varies from machine to machine, so it
 * is held to its ceiling and never to a baseline.
 */
data class Baseline(
    val overall: Map<String, Double> = emptyMap(),
    val byType: Map<String, Map<String, Double>> = emptyMap(),
    val questions: Map<String, Map<String, Double>> = emptyMap(),
) {
    companion object {
        /** The baseline a run would write: its scores, rounded as the report rounds them. */
        fun of(report: EvalReport): Baseline =
            Baseline(
                overall = rounded(report.overall.scores),
                byType = report.byType.toSortedMap().mapValues { rounded(it.value.scores) },
                questions = report.questions.sortedBy { it.question.id }.associate { it.question.id to rounded(it.scores) },
            )

        private fun rounded(scores: Scores): Map<String, Double> = scores.byName().mapValues { ReportWriter.round(it.value) }
    }
}

/**
 * Catches slow drift (#32 FR6): a query type, or the run as a whole, whose score fell by more than
 * [tolerance] below the baseline fails, even when it is still above its absolute threshold. A type or
 * a metric the baseline does not name has nothing to regress from.
 */
class BaselineComparator(
    private val tolerance: Double = DEFAULT_TOLERANCE,
) {
    fun compare(
        report: EvalReport,
        baseline: Baseline,
    ): List<Failure> {
        val overall = regressions(OVERALL, report.overall.scores, baseline.overall)
        val byType =
            report.byType.toSortedMap().flatMap { (type, aggregate) ->
                regressions(type, aggregate.scores, baseline.byType[type].orEmpty())
            }
        return byType + overall
    }

    private fun regressions(
        type: String,
        scores: Scores,
        accepted: Map<String, Double>,
    ): List<Failure> {
        val current = scores.byName()
        return Scores.NAMES.mapNotNull { metric ->
            val now = current[metric] ?: return@mapNotNull null
            val before = accepted[metric] ?: return@mapNotNull null
            if (before - now > tolerance + EPSILON) {
                Failure(
                    Failure.regression(tolerance),
                    type = type,
                    detail = "$type $metric ${Failure.format(now)} < baseline ${Failure.format(before)}",
                )
            } else {
                null
            }
        }
    }

    companion object {
        const val DEFAULT_TOLERANCE = 0.02
        const val OVERALL = "overall"
        private const val EPSILON = 1e-9
    }
}
