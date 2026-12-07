package com.repodatagraph.eval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Node and edge precision, recall and F1, weighted recall and the aggregates (#32 FR3). */
class ScorerTest {
    private val scorer = Scorer(EdgeMatcher(mapOf("OWNED_BY_REPO" to "OWNS_RESOURCE")))

    private fun question(
        nodes: List<String>,
        edges: List<EdgeTriple>? = null,
        forbidden: List<String> = emptyList(),
    ) = Question(id = "q", query = "blastRadius", expected = Expected(nodes, edges, forbidden))

    @Test
    fun `an exact answer scores 1 everywhere`() {
        val result = scorer.score(question(listOf("A:a", "B:b")), Answer(mapOf("A:a" to null, "B:b" to null)), 12)

        assertEquals(Scores(1.0, 1.0, 1.0, 1.0), result.scores)
        assertEquals(emptyList<String>(), result.missing)
        assertEquals(emptyList<String>(), result.unexpected)
        assertEquals(12, result.latencyMs)
    }

    @Test
    fun `nothing expected and nothing returned is a perfect answer`() {
        val result = scorer.score(question(emptyList()), Answer(), 0)

        assertEquals(Scores(1.0, 1.0, 1.0, 1.0), result.scores)
    }

    @Test
    fun `an empty answer claims nothing false but finds nothing`() {
        val result = scorer.score(question(listOf("A:a", "B:b")), Answer(), 0)

        assertEquals(1.0, result.scores.precision)
        assertEquals(0.0, result.scores.recall)
        assertEquals(0.0, result.scores.f1)
        assertEquals(0.0, result.scores.weightedRecall)
        assertEquals(listOf("A:a", "B:b"), result.missing)
    }

    @Test
    fun `an answer when none was expected has no precision but nothing to miss`() {
        val result = scorer.score(question(emptyList()), Answer(mapOf("A:a" to null)), 0)

        assertEquals(0.0, result.scores.precision)
        assertEquals(1.0, result.scores.recall)
        assertEquals(0.0, result.scores.f1)
        assertEquals(listOf("A:a"), result.unexpected)
    }

    @Test
    fun `a partial answer scores its share both ways`() {
        val result =
            scorer.score(
                question(listOf("A:a", "B:b", "C:c")),
                Answer(mapOf("A:a" to null, "B:b" to null, "X:x" to null, "Y:y" to null)),
                0,
            )

        assertEquals(0.5, result.scores.precision)
        assertEquals(2.0 / 3, result.scores.recall, 1e-12)
        assertEquals(2 * 0.5 * (2.0 / 3) / (0.5 + 2.0 / 3), result.scores.f1, 1e-12)
        assertEquals(listOf("C:c"), result.missing)
        assertEquals(listOf("X:x", "Y:y"), result.unexpected)
    }

    @Test
    fun `weighted recall counts each expected node at the confidence it was returned with, 1 where none was given`() {
        val result = scorer.score(question(listOf("A:a", "B:b", "C:c", "D:d")), Answer(mapOf("A:a" to 0.5, "B:b" to null, "C:c" to 0.9)), 0)

        assertEquals((0.5 + 1.0 + 0.9) / 4, result.scores.weightedRecall, 1e-12)
        assertEquals(0.75, result.scores.recall)
    }

    @Test
    fun `edges are unscored unless the question names them`() {
        val result = scorer.score(question(listOf("A:a")), Answer(mapOf("A:a" to null), setOf(EdgeTriple("X", "A:a", "B:b"))), 0)

        assertNull(result.scores.edgePrecision)
        assertNull(result.scores.edgeRecall)
        assertNull(result.scores.edgeF1)
        assertEquals(setOf("precision", "recall", "f1", "weightedRecall"), result.scores.byName().keys)
    }

    @Test
    fun `edges are scored as typed triples, an inverse put back the way it is stored`() {
        val expected =
            listOf(EdgeTriple("OWNS_RESOURCE", "Repository:r", "CloudResource:c"), EdgeTriple("OWNED_BY", "Repository:r", "Team:t"))
        val returned =
            setOf(EdgeTriple("OWNED_BY_REPO", "CloudResource:c", "Repository:r"), EdgeTriple("DEPENDS_ON", "Repository:r", "Repository:s"))

        val result = scorer.score(question(emptyList(), expected), Answer(edges = returned), 0)

        assertEquals(0.5, result.scores.edgePrecision)
        assertEquals(0.5, result.scores.edgeRecall)
        assertEquals(0.5, result.scores.edgeF1)
        assertEquals(listOf(EdgeTriple("OWNED_BY", "Repository:r", "Team:t")), result.missingEdges)
        assertEquals(listOf(EdgeTriple("DEPENDS_ON", "Repository:r", "Repository:s")), result.unexpectedEdges)
    }

    @Test
    fun `a forbidden node returned is a hit`() {
        val result = scorer.score(question(listOf("A:a"), forbidden = listOf("B:b", "C:c")), Answer(mapOf("A:a" to null, "B:b" to 0.4)), 0)

        assertEquals(listOf("B:b"), result.forbiddenHits)
    }

    @Test
    fun `an unanswered question finds nothing it expected, and says why`() {
        val result = scorer.unanswered(question(listOf("A:a")), 7, "HTTP 403")

        assertEquals(0.0, result.scores.precision)
        assertEquals(0.0, result.scores.recall)
        assertEquals("HTTP 403", result.error)
    }

    @Test
    fun `aggregates are macro averages over the questions that scored each metric, with a nearest-rank p95`() {
        val one = scorer.score(question(listOf("A:a"), listOf(EdgeTriple("E", "A:a", "B:b"))), Answer(mapOf("A:a" to null)), 10)
        val two = scorer.score(question(listOf("A:a", "B:b")), Answer(mapOf("A:a" to null)), 30)

        val aggregate = Scorer.aggregate(listOf(one, two))

        assertEquals(0.75, aggregate.scores.recall)
        assertEquals(1.0, aggregate.scores.precision)
        assertEquals(1.0, aggregate.scores.edgePrecision, "only the first scored edges: it returned none, claiming nothing false")
        assertEquals(0.0, aggregate.scores.edgeRecall)
        assertEquals(30, aggregate.latencyP95Ms)
        assertEquals(2, aggregate.questions)
    }

    @Test
    fun `p95 takes the nearest rank`() {
        assertEquals(0, Scorer.p95(emptyList()))
        assertEquals(5, Scorer.p95(listOf(5)))
        assertEquals(95, Scorer.p95((1L..100L).toList().shuffled(java.util.Random(1))))
        assertEquals(19, Scorer.p95((1L..20L).toList()))
    }
}
