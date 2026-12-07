package com.repodatagraph.eval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A score that fell more than the tolerance below the baseline fails, above its threshold or not (#32 FR6). */
class BaselineComparatorTest {
    private fun report(
        blastRadius: Scores,
        overall: Scores = blastRadius,
    ) = EvalReport(
        runAt = "2026-12-01T10:00:00Z",
        gitSha = "abc",
        ontologyVersion = "1.15.0",
        policyRevision = "sdlc-authz-1.4.0",
        overall = Aggregate(overall, 100, 8),
        byType = mapOf("blastRadius" to Aggregate(blastRadius, 100, 8)),
        questions = emptyList(),
        failures = emptyList(),
    )

    private val baseline = Baseline(byType = mapOf("blastRadius" to mapOf("recall" to 0.95, "precision" to 1.0)))

    @Test
    fun `a drop beyond the tolerance is a regression`() {
        val failures = BaselineComparator(0.02).compare(report(Scores(1.0, 0.90, 0.95, 0.9)), baseline)

        assertEquals(
            listOf(Failure("regression > 0.02 vs baseline", type = "blastRadius", detail = "blastRadius recall 0.90 < baseline 0.95")),
            failures,
        )
    }

    @Test
    fun `a drop within the tolerance, or exactly at it, is not`() {
        assertEquals(emptyList<Failure>(), BaselineComparator(0.02).compare(report(Scores(1.0, 0.94, 0.97, 0.94)), baseline))
        assertEquals(emptyList<Failure>(), BaselineComparator(0.02).compare(report(Scores(1.0, 0.93, 0.96, 0.93)), baseline))
    }

    @Test
    fun `an improvement is not a regression`() {
        assertEquals(emptyList<Failure>(), BaselineComparator().compare(report(Scores(1.0, 1.0, 1.0, 1.0)), baseline))
    }

    @Test
    fun `the tolerance is configurable`() {
        assertEquals(emptyList<Failure>(), BaselineComparator(0.05).compare(report(Scores(1.0, 0.90, 0.95, 0.9)), baseline))
    }

    @Test
    fun `the run as a whole is compared as well`() {
        val failures =
            BaselineComparator().compare(
                report(Scores(1.0, 1.0, 1.0, 1.0), overall = Scores(0.9, 1.0, 0.95, 1.0)),
                Baseline(overall = mapOf("precision" to 1.0)),
            )

        assertEquals(listOf("overall precision 0.90 < baseline 1.00"), failures.map { it.detail })
        assertEquals("overall", failures.single().type)
    }

    @Test
    fun `a type or metric the baseline does not name has nothing to regress from`() {
        assertEquals(emptyList<Failure>(), BaselineComparator().compare(report(Scores(0.1, 0.1, 0.1, 0.1)), Baseline()))
    }

    @Test
    fun `the baseline a run writes is its scores, rounded, without latency`() {
        val result = QuestionResult(Question(id = "q-1", query = "blastRadius"), Scores(1.0, 2.0 / 3, 0.8, 2.0 / 3), latencyMs = 50)
        val baseline = Baseline.of(report(Scores(1.0, 2.0 / 3, 0.8, 2.0 / 3)).copy(questions = listOf(result)))

        assertEquals(mapOf("precision" to 1.0, "recall" to 0.6667, "f1" to 0.8, "weightedRecall" to 0.6667), baseline.byType["blastRadius"])
        assertEquals(0.6667, baseline.questions.getValue("q-1")["recall"])
    }
}
