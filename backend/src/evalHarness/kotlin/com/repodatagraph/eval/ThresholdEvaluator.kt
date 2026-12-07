package com.repodatagraph.eval

/**
 * The thresholds a run is held to (#32 FR4), as `eval/thresholds.yaml` declares them: a floor for
 * each metric of each query type, and a ceiling on every type's p95 latency, which a type may lower or
 * raise for itself.
 */
data class ThresholdConfig(
    val byType: Map<String, Map<String, Double>> = emptyMap(),
    val latencyP95Ms: Long = DEFAULT_LATENCY_P95_MS,
) {
    /** The floors [type] is held to, without its latency ceiling. */
    fun floors(type: String): Map<String, Double> = byType[type].orEmpty() - Scores.LATENCY_P95_MS

    fun latencyCeiling(type: String): Long = byType[type]?.get(Scores.LATENCY_P95_MS)?.toLong() ?: latencyP95Ms

    companion object {
        const val DEFAULT_LATENCY_P95_MS = 1500L
    }
}

/**
 * Decides whether a question or a query type passed (#32 FR4).
 *
 * A question is held to its own thresholds and, for every metric it names none for, to its type's.
 * A query type's macro average is held to the type's. A metric that was not scored, an edge metric
 * of a question that names no edges, is not held to anything. A forbidden node returned fails the
 * question whatever it scored, and so does a query that did not answer.
 */
class ThresholdEvaluator(
    private val config: ThresholdConfig,
) {
    fun evaluate(result: QuestionResult): List<Failure> {
        val question = result.question
        val failures = mutableListOf<Failure>()
        result.error?.let { failures += Failure(Failure.QUERY_FAILED, question = question.id, type = question.query, detail = it) }
        if (result.forbiddenHits.isNotEmpty()) {
            failures +=
                Failure(Failure.FORBIDDEN, question = question.id, type = question.query, detail = result.forbiddenHits.joinToString())
        }
        val floors = config.floors(question.query) + question.thresholds - Scores.LATENCY_P95_MS
        failures += belowFloors(result.scores, floors).map { it.copy(question = question.id, type = question.query) }
        return failures
    }

    fun evaluate(
        type: String,
        aggregate: Aggregate,
    ): List<Failure> {
        val failures = belowFloors(aggregate.scores, config.floors(type)).map { it.copy(type = type) }.toMutableList()
        val ceiling = config.latencyCeiling(type)
        if (aggregate.latencyP95Ms > ceiling) {
            failures += Failure(Failure.LATENCY, type = type, detail = "p95 ${aggregate.latencyP95Ms} ms > $ceiling ms")
        }
        return failures
    }

    private fun belowFloors(
        scores: Scores,
        floors: Map<String, Double>,
    ): List<Failure> {
        val scored = scores.byName()
        return floors.entries
            .sortedBy { Scores.NAMES.indexOf(it.key) }
            .mapNotNull { (metric, floor) ->
                val score = scored[metric] ?: return@mapNotNull null
                if (score + EPSILON < floor) {
                    Failure(Failure.BELOW_THRESHOLD, detail = "$metric ${Failure.format(score)} < ${Failure.format(floor)}")
                } else {
                    null
                }
            }
    }

    private companion object {
        /** Scores are ratios of small counts; a floor met exactly must not fail on rounding. */
        const val EPSILON = 1e-9
    }
}
