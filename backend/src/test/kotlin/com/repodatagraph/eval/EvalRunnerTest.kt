package com.repodatagraph.eval

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The runner (#32): seeds each fixture set once, registers the agents that ask, asks each question
 * once to warm up and once timed, scores it and fails the run on a red question, a red type or a
 * regression. The suite's verdict is this report's, so a red question fails evalTest.
 */
class EvalRunnerTest {
    private val json = ObjectMapper()
    private val fixtures =
        mapOf(
            "core" to Fixture("core", listOf(FixtureNode("Repository", "r"), FixtureNode("Team", "t"))),
            "aws" to Fixture("aws", listOf(FixtureNode("CloudResource", "c"))),
        )

    private class FakeTarget(
        private val answers: Map<String, String>,
    ) : EvalTarget {
        val seeded = mutableListOf<List<String>>()
        val registered = mutableListOf<Set<EvalSubject>>()
        val asked = mutableListOf<String>()

        override fun seed(graph: SeedGraph) {
            seeded += graph.nodes.map { it.id }
        }

        override fun register(subjects: Set<EvalSubject>) {
            registered += subjects
        }

        override fun ask(question: Question): QueryResponse {
            asked += question.id
            val answer = answers[question.id] ?: return QueryResponse(error = "HTTP 403: refused")
            return QueryResponse(data = ObjectMapper().readTree(answer))
        }
    }

    private val ticks = generateSequence(0L) { it + 5_000_000L }.iterator()

    private fun runner(
        target: EvalTarget,
        thresholds: ThresholdConfig = ThresholdConfig(mapOf("findNode" to mapOf("recall" to 1.0))),
    ) = EvalRunner(
        target = target,
        fixtures = fixtures::getValue,
        thresholds = ThresholdEvaluator(thresholds),
        clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC),
        ticker = { ticks.next() },
    )

    private fun find(
        id: String,
        node: String,
        fixtures: List<String> = listOf("core"),
        subject: EvalSubject = EvalSubject(),
    ) = Question(
        id = id,
        query = "findNode",
        variables = mapOf("id" to node),
        fixtures = fixtures,
        expected = Expected(listOf(node)),
        subject = subject,
    )

    private fun found(node: String) = """{"node":{"id":"$node"}}"""

    private val metadata = RunMetadata("abc", "1.15.0", "sdlc-authz-1.4.0")

    @Test
    fun `each fixture set is seeded once, and only the agents that ask are registered`() {
        val viewer = EvalSubject(EvalSubject.USER, roles = listOf("viewer"))
        val target = FakeTarget(mapOf("q-1" to found("Repository:r"), "q-2" to found("Team:t"), "q-3" to found("CloudResource:c")))

        val report =
            runner(target).run(
                listOf(
                    find("q-1", "Repository:r"),
                    find("q-2", "Team:t", subject = viewer),
                    find("q-3", "CloudResource:c", listOf("core", "aws")),
                ),
                metadata,
            )

        assertEquals(listOf(listOf("Repository:r", "Team:t"), listOf("Repository:r", "Team:t", "CloudResource:c")), target.seeded)
        assertEquals(listOf(setOf(EvalSubject()), setOf(EvalSubject())), target.registered)
        assertEquals(listOf("q-1", "q-1", "q-2", "q-2", "q-3", "q-3"), target.asked, "each asked to warm up, then timed")
        assertTrue(report.passed, report.failures.toString())
        assertEquals(5, report.questions.first().latencyMs)
        assertEquals("2026-12-01T10:00:00Z", report.runAt)
        assertEquals(3, report.overall.questions)
        assertEquals(setOf("findNode"), report.byType.keys)
    }

    @Test
    fun `a red question fails the run and is listed under failures`() {
        val target = FakeTarget(mapOf("q-1" to found("Repository:r"), "q-2" to """{"node":null}"""))

        val report = runner(target).run(listOf(find("q-1", "Repository:r"), find("q-2", "Team:t")), metadata)

        assertFalse(report.passed)
        assertEquals(listOf("q-2"), report.failures.mapNotNull { it.question })
        assertEquals(
            0.0,
            report.questions
                .single { it.question.id == "q-2" }
                .scores.recall,
        )
        assertTrue(report.failures.any { it.question == null && it.type == "findNode" }, "the type's average is red too")
        assertTrue(ReportWriter().json(report).path("failures").any { it.path("question").asText() == "q-2" })
    }

    @Test
    fun `a question the application refused fails with the reason`() {
        val report = runner(FakeTarget(emptyMap())).run(listOf(find("q-1", "Repository:r")), metadata)

        assertEquals(Failure.QUERY_FAILED, report.failures.first().reason)
        assertEquals("HTTP 403: refused", report.questions.single().error)
    }

    @Test
    fun `a regression from the baseline fails a run that met every threshold`() {
        val target = FakeTarget(mapOf("q-1" to found("Repository:r"), "q-2" to """{"node":null}"""))
        val lenient = ThresholdConfig(mapOf("findNode" to mapOf("recall" to 0.5)))
        val questions = listOf(find("q-1", "Repository:r"), find("q-2", "Team:t").copy(thresholds = mapOf("recall" to 0.0)))

        val report = runner(target, lenient).run(questions, metadata, Baseline(byType = mapOf("findNode" to mapOf("recall" to 1.0))))

        assertEquals(listOf("regression > 0.02 vs baseline"), report.failures.map { it.reason })
        assertEquals(
            json.readTree("0.5").asDouble(),
            report.byType
                .getValue("findNode")
                .scores.recall,
        )
    }
}
