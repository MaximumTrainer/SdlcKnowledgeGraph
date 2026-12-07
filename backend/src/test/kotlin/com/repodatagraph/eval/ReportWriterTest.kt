package com.repodatagraph.eval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** report.json for a program and report.md for a person, with each score's change since the baseline (#32 FR5). */
class ReportWriterTest {
    private val failing =
        QuestionResult(
            question =
                Question(
                    id = "q-blast",
                    query = "blastRadius",
                    tags = listOf("aws"),
                    subject = EvalSubject(EvalSubject.USER, roles = listOf("viewer")),
                ),
            scores = Scores(1.0, 2.0 / 3, 0.8, 0.6333, 1.0, 0.5, 2.0 / 3),
            latencyMs = 42,
            missing = listOf("CloudResource:lambda"),
            unexpected = listOf("Repository:billing"),
            missingEdges = listOf(EdgeTriple("OWNS_RESOURCE", "Repository:payments", "CloudResource:lambda")),
            forbiddenHits = listOf("Repository:billing"),
            failures = listOf(Failure(Failure.FORBIDDEN, "q-blast", "blastRadius", "Repository:billing")),
        )
    private val passing = QuestionResult(Question(id = "q-find", query = "findNode"), Scores(1.0, 1.0, 1.0, 1.0), latencyMs = 8)

    private val report =
        EvalReport(
            runAt = "2026-12-01T10:00:00Z",
            gitSha = "9fceb02d",
            ontologyVersion = "1.15.0",
            policyRevision = "sdlc-authz-1.4.0",
            overall = Aggregate(Scores(1.0, 0.8333, 0.9, 0.8167), 42, 2),
            byType =
                mapOf(
                    "findNode" to Aggregate(Scores(1.0, 1.0, 1.0, 1.0), 8, 1),
                    "blastRadius" to Aggregate(Scores(1.0, 2.0 / 3, 0.8, 0.6333, 1.0, 0.5, 2.0 / 3), 42, 1),
                ),
            questions = listOf(failing, passing),
            failures = failing.failures,
        )

    @Test
    fun `the JSON report holds the run, its scores overall and by type, every question and every failure`() {
        val json = ReportWriter().json(report)

        assertEquals("2026-12-01T10:00:00Z", json.path("runAt").asText())
        assertEquals("9fceb02d", json.path("gitSha").asText())
        assertEquals("1.15.0", json.path("ontologyVersion").asText())
        assertEquals("sdlc-authz-1.4.0", json.path("policyRevision").asText())
        assertFalse(json.path("passed").asBoolean())
        assertEquals(0.9, json.path("overall").path("f1").asDouble())
        assertEquals(42, json.path("overall").path("latencyP95Ms").asInt())
        assertEquals(
            0.6667,
            json
                .path("byType")
                .path("blastRadius")
                .path("recall")
                .asDouble(),
            "rounded to four places",
        )
        assertEquals(
            listOf("blastRadius", "findNode"),
            json
                .path("byType")
                .fieldNames()
                .asSequence()
                .toList(),
            "types in order",
        )
        assertTrue(
            json
                .path("byType")
                .path("findNode")
                .path("edgeF1")
                .isMissingNode,
            "edges unscored",
        )
    }

    @Test
    fun `each question in the JSON report says what it missed, what it should not have named, and why it failed`() {
        val json = ReportWriter().json(report)
        val question = json.path("questions").first()
        assertEquals("q-blast", question.path("id").asText())
        assertEquals("user", question.path("subject").path("kind").asText())
        assertEquals(
            "viewer",
            question
                .path("subject")
                .path("roles")
                .first()
                .asText(),
        )
        assertEquals("CloudResource:lambda", question.path("missing").first().asText())
        assertEquals("Repository:billing", question.path("unexpected").first().asText())
        assertEquals(
            "OWNS_RESOURCE",
            question
                .path("missingEdges")
                .first()
                .path("type")
                .asText(),
        )
        assertEquals("Repository:billing", question.path("forbiddenHits").first().asText())
        assertEquals(42, question.path("latencyMs").asInt())
        assertEquals(
            "forbidden node",
            question
                .path("failures")
                .first()
                .path("reason")
                .asText(),
        )

        val failure = json.path("failures").first()
        assertEquals("q-blast", failure.path("question").asText())
        assertEquals("blastRadius", failure.path("type").asText())
        assertEquals("forbidden node", failure.path("reason").asText())
    }

    @Test
    fun `the Markdown report has a row per scope and per question, a verdict and the failures`() {
        val markdown = ReportWriter().markdown(report)

        assertTrue("on `9fceb02d`, ontology 1.15.0, policy sdlc-authz-1.4.0: **failed**" in markdown, markdown)
        assertTrue("| overall | 2 | 1.00 | 0.83 | 0.90 | 0.82 | n/a | 42 |" in markdown, markdown)
        assertTrue("| blastRadius | 1 | 1.00 | 0.67 | 0.80 | 0.63 | 0.67 | 42 |" in markdown, markdown)
        assertTrue("## Failures" in markdown)
        assertTrue("- `q-blast`: blastRadius: forbidden node: Repository:billing" in markdown, markdown)
        assertTrue("| `q-find` | findNode | 1.00 | 1.00 | 1.00 | n/a | 8 | pass |" in markdown, markdown)
        assertTrue("| `q-blast` | blastRadius |" in markdown && "**fail**" in markdown, markdown)
    }

    @Test
    fun `a score that moved since the baseline shows by how much`() {
        val baseline =
            Baseline(
                overall = mapOf("recall" to 0.8333),
                byType = mapOf("blastRadius" to mapOf("recall" to 0.95, "precision" to 1.0)),
                questions = mapOf("q-blast" to mapOf("recall" to 1.0)),
            )

        val markdown = ReportWriter().markdown(report, baseline)

        assertTrue("| blastRadius | 1 | 1.00 | 0.67 (-0.28) |" in markdown, markdown)
        assertTrue("| overall | 2 | 1.00 | 0.83 | " in markdown, "unchanged shows no delta: $markdown")
        assertTrue("| `q-blast` | blastRadius | 1.00 | 0.67 (-0.33) |" in markdown, markdown)
    }

    @Test
    fun `a passing run has no failures section`() {
        val markdown = ReportWriter().markdown(report.copy(failures = emptyList(), questions = listOf(passing)))

        assertTrue("**passed**" in markdown)
        assertFalse("## Failures" in markdown)
    }
}
