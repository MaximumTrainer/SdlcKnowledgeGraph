package com.repodatagraph.eval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The golden set under eval/ is well formed without a graph (#32 FR1, FR7): every question parses,
 * names a persisted query and fixtures that exist, and expects only nodes its fixtures hold; and the
 * set has the questions FR7 asks for. evalTest then scores it against the application.
 */
class GoldenSetTest {
    private val eval = Path.of(System.getProperty("eval.dir", "../eval"))
    private val questions = QuestionLoader().loadAll(eval.resolve("questions"))
    private val fixtures = FixtureLoader(eval.resolve("fixtures"))
    private val persisted =
        Files.list(Path.of("src/main/resources/graphql/persisted")).use { files ->
            files.map { it.fileName.toString().removeSuffix(".graphql") }.toList().toSet()
        }

    @Test
    fun `the set has at least the questions FR7 asks for`() {
        val byType = questions.groupingBy { it.query }.eachCount()

        assertTrue(byType.getValue("findNode") >= 5, "$byType")
        assertTrue(byType.getValue("whoOwns") >= 5, "$byType")
        assertTrue(byType.getValue("blastRadius") >= 8, "$byType")
        assertTrue(byType.getValue("whyDeployFailed") >= 5, "$byType")
        assertTrue(byType.getValue("nodeNeighbourhood") >= 2, "$byType")
        assertTrue(questions.size >= 25, "${questions.size} questions")
        assertTrue(questions.count { it.subject != EvalSubject() } >= 3, "at least three policy-filtered questions")
        val lowConfidence = questions.filter { "low-confidence" in it.tags }
        assertTrue(lowConfidence.size >= 3, "at least three questions on inferred low-confidence edges")
        assertTrue(lowConfidence.all { it.variables["minConfidence"] == 0.5 && it.expected.forbidden.isNotEmpty() }, "$lowConfidence")
    }

    @Test
    fun `every question asks a persisted query of fixtures that exist`() {
        questions.forEach { question ->
            assertTrue(question.query in persisted, "${question.id} asks ${question.query}")
            assertTrue(question.fixtures.isNotEmpty(), "${question.id} names no fixtures")
            question.fixtures.forEach { fixtures.load(it) }
        }
    }

    @Test
    fun `every node a question expects or forbids is one its fixtures hold, or a reason`() {
        questions.forEach { question ->
            val graph = fixtures.graph(question.fixtures.map(fixtures::load))
            val ids = graph.nodes.map { it.id }.toSet()
            val named = question.expected.nodes + question.expected.forbidden
            val unknown = named.filterNot { it in ids || it.startsWith(AnswerExtractor.REASON) }
            assertEquals(emptyList<String>(), unknown, question.id)
            question.expected.edges.orEmpty().forEach { edge ->
                assertTrue(
                    graph.edges.any { it.type == edge.type && it.from.id == edge.from && it.to.id == edge.to },
                    "${question.id}: $edge",
                )
            }
        }
    }

    @Test
    fun `the thresholds name only known query types and metrics`() {
        val config = QuestionLoader().thresholds(eval.resolve("thresholds.yaml"))

        assertTrue(config.byType.keys.all { it in persisted }, "${config.byType.keys}")
        assertEquals(1500, config.latencyP95Ms)
    }
}
