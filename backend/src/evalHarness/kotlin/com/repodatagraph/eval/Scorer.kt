package com.repodatagraph.eval

import kotlin.math.ceil

/**
 * Scores an answer against its question's expectation (#32 FR3).
 *
 * - Node precision is the share of returned nodes that were expected, recall the share of expected
 *   nodes returned, and F1 their harmonic mean. An answer that returns nothing has precision 1.0:
 *   it claimed nothing false. A question that expects nothing has recall 1.0: there was nothing to
 *   miss. Both empty scores 1.0 across the board.
 * - Edge precision, recall and F1 are the same over `(type, from, to)` triples, and are scored only
 *   when the question names its expected edges.
 * - Weighted recall sums the confidence the answer gave each expected node it returned (1.0 where it
 *   gave none) over the number expected, so a node found only through a doubtful path counts for less.
 * - A forbidden node returned is recorded as a hit, which [ThresholdEvaluator] makes a hard failure.
 */
class Scorer(
    private val edges: EdgeMatcher = EdgeMatcher(),
) {
    fun score(
        question: Question,
        answer: Answer,
        latencyMs: Long,
    ): QuestionResult {
        val expected = question.expected.nodes.toSet()
        val returned = answer.nodes.keys
        val found = expected intersect returned
        val precision = ratio(found.size, returned.size)
        val recall = ratio(found.size, expected.size)
        val weighted =
            if (expected.isEmpty()) FULL else found.sumOf { answer.nodes[it] ?: FULL } / expected.size

        val edgeMatch = question.expected.edges?.let { edges.match(it, answer.edges) }
        val edgePrecision = edgeMatch?.let { ratio(it.found.size, it.returned) }
        val edgeRecall = edgeMatch?.let { ratio(it.found.size, it.expected) }

        return QuestionResult(
            question = question,
            scores =
                Scores(
                    precision = precision,
                    recall = recall,
                    f1 = f1(precision, recall),
                    weightedRecall = weighted,
                    edgePrecision = edgePrecision,
                    edgeRecall = edgeRecall,
                    edgeF1 = if (edgePrecision != null && edgeRecall != null) f1(edgePrecision, edgeRecall) else null,
                ),
            latencyMs = latencyMs,
            missing = (expected - returned).sorted(),
            unexpected = (returned - expected).sorted(),
            missingEdges = edgeMatch?.missing.orEmpty(),
            unexpectedEdges = edgeMatch?.unexpected.orEmpty(),
            forbiddenHits =
                question.expected.forbidden
                    .filter { it in returned }
                    .sorted(),
        )
    }

    /** A question that could not be answered: nothing returned, so nothing expected was found. */
    fun unanswered(
        question: Question,
        latencyMs: Long,
        error: String,
    ): QuestionResult =
        score(question, Answer(), latencyMs).let { result ->
            val recall = if (question.expected.nodes.isEmpty()) FULL else 0.0
            result.copy(
                scores = result.scores.copy(precision = 0.0, recall = recall, f1 = 0.0, weightedRecall = recall),
                error = error,
            )
        }

    companion object {
        private const val FULL = 1.0
        private const val PERCENTILE = 0.95

        /** [part] over [whole], or 1.0 when there is no whole: nothing claimed, or nothing to find. */
        fun ratio(
            part: Int,
            whole: Int,
        ): Double = if (whole == 0) FULL else part.toDouble() / whole

        fun f1(
            precision: Double,
            recall: Double,
        ): Double = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)

        /** The macro average of [results]' scores, each metric over the questions that scored it. */
        fun aggregate(results: List<QuestionResult>): Aggregate {
            fun mean(metric: (Scores) -> Double?): Double? = results.mapNotNull { metric(it.scores) }.takeIf { it.isNotEmpty() }?.average()
            return Aggregate(
                scores =
                    Scores(
                        precision = mean { it.precision } ?: FULL,
                        recall = mean { it.recall } ?: FULL,
                        f1 = mean { it.f1 } ?: FULL,
                        weightedRecall = mean { it.weightedRecall } ?: FULL,
                        edgePrecision = mean { it.edgePrecision },
                        edgeRecall = mean { it.edgeRecall },
                        edgeF1 = mean { it.edgeF1 },
                    ),
                latencyP95Ms = p95(results.map { it.latencyMs }),
                questions = results.size,
            )
        }

        /** The 95th percentile by nearest rank; 0 for no samples. */
        fun p95(samples: List<Long>): Long {
            if (samples.isEmpty()) return 0
            val sorted = samples.sorted()
            return sorted[(ceil(PERCENTILE * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        }
    }
}
