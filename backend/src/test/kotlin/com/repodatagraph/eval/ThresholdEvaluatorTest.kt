package com.repodatagraph.eval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A question is held to its own thresholds, then its type's; a type to its own; forbidden fails hard (#32 FR4). */
class ThresholdEvaluatorTest {
    private val config =
        ThresholdConfig(
            byType =
                mapOf(
                    "blastRadius" to mapOf("precision" to 0.9, "recall" to 0.85),
                    "whoOwns" to mapOf("precision" to 1.0, "recall" to 1.0, "edgeRecall" to 1.0, "latencyP95Ms" to 200.0),
                ),
            latencyP95Ms = 1500,
        )
    private val evaluator = ThresholdEvaluator(config)

    private fun result(
        query: String = "blastRadius",
        scores: Scores,
        thresholds: Map<String, Double> = emptyMap(),
        forbiddenHits: List<String> = emptyList(),
        error: String? = null,
    ) = QuestionResult(
        question = Question(id = "q-1", query = query, thresholds = thresholds),
        scores = scores,
        latencyMs = 10,
        forbiddenHits = forbiddenHits,
        error = error,
    )

    @Test
    fun `a question meeting its type's floors passes, a floor met exactly included`() {
        assertEquals(emptyList<Failure>(), evaluator.evaluate(result(scores = Scores(0.9, 0.85, 0.87, 0.85))))
    }

    @Test
    fun `a question below its type's floor fails, naming the metric`() {
        val failures = evaluator.evaluate(result(scores = Scores(1.0, 0.8, 0.89, 0.8)))

        assertEquals(listOf(Failure(Failure.BELOW_THRESHOLD, "q-1", "blastRadius", "recall 0.80 < 0.85")), failures)
    }

    @Test
    fun `a question's own threshold wins over its type's`() {
        val stricter = evaluator.evaluate(result(scores = Scores(1.0, 0.86, 0.92, 0.86), thresholds = mapOf("recall" to 0.9)))
        val looser = evaluator.evaluate(result(scores = Scores(1.0, 0.6, 0.75, 0.6), thresholds = mapOf("recall" to 0.5)))

        assertEquals(listOf("recall 0.86 < 0.90"), stricter.map { it.detail })
        assertEquals(emptyList<Failure>(), looser)
    }

    @Test
    fun `a metric that was not scored is held to nothing`() {
        assertEquals(emptyList<Failure>(), evaluator.evaluate(result("whoOwns", Scores(1.0, 1.0, 1.0, 1.0))))
        assertEquals(
            listOf("edgeRecall 0.50 < 1.00"),
            evaluator.evaluate(result("whoOwns", Scores(1.0, 1.0, 1.0, 1.0, 1.0, 0.5, 0.67))).map { it.detail },
        )
    }

    @Test
    fun `a type with no floors holds its questions to nothing`() {
        assertEquals(emptyList<Failure>(), evaluator.evaluate(result("recentDeployments", Scores(0.0, 0.0, 0.0, 0.0))))
    }

    @Test
    fun `a forbidden node returned fails the question whatever it scored`() {
        val failures =
            evaluator.evaluate(
                result(scores = Scores(1.0, 1.0, 1.0, 1.0), forbiddenHits = listOf("Repository:github.com/acme/billing")),
            )

        assertEquals(listOf(Failure(Failure.FORBIDDEN, "q-1", "blastRadius", "Repository:github.com/acme/billing")), failures)
    }

    @Test
    fun `a query that did not answer fails`() {
        val failures = evaluator.evaluate(result(scores = Scores(0.0, 0.0, 0.0, 0.0), error = "HTTP 403: refused"))

        assertEquals(Failure.QUERY_FAILED, failures.first().reason)
        assertEquals("HTTP 403: refused", failures.first().detail)
    }

    @Test
    fun `a type's macro average is held to the type's floors`() {
        val failures = evaluator.evaluate("blastRadius", Aggregate(Scores(0.88, 0.9, 0.89, 0.9), latencyP95Ms = 100, questions = 8))

        assertEquals(listOf(Failure(Failure.BELOW_THRESHOLD, type = "blastRadius", detail = "precision 0.88 < 0.90")), failures)
    }

    @Test
    fun `a type's p95 latency is held to the global ceiling, or its own`() {
        val global = evaluator.evaluate("blastRadius", Aggregate(Scores(1.0, 1.0, 1.0, 1.0), latencyP95Ms = 1501, questions = 8))
        val own = evaluator.evaluate("whoOwns", Aggregate(Scores(1.0, 1.0, 1.0, 1.0), latencyP95Ms = 201, questions = 5))

        assertEquals(listOf(Failure(Failure.LATENCY, type = "blastRadius", detail = "p95 1501 ms > 1500 ms")), global)
        assertEquals(listOf("p95 201 ms > 200 ms"), own.map { it.detail })
    }
}
