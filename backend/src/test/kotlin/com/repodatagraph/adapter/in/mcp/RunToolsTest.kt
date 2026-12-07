package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The ledger's tools (#78 FR9): `start_run`, `record_decision` and `finish_run`, each the REST request
 * it stands for. `record_decision` answers the trailer to paste into a commit or pull request, so an
 * outcome can name the decision. The run is the one named, or the one the host set on the caller with
 * `X-Sdlc-Run-Id`; inside a run, what a read tool answered is recorded as consulted.
 */
class RunToolsTest {
    private val mapper = jacksonObjectMapper()
    private val sent = mutableListOf<ApiCall>()
    private val answers = ArrayDeque<ApiAnswer>()
    private val calls =
        McpToolCalls({ call, _ ->
            sent += call
            answers.removeFirstOrNull() ?: ApiAnswer(200, mapper.readTree("{}"))
        }, mapper)
    private val agent =
        McpCaller(
            authorization = "Bearer t",
            subject = "copilot",
            kind = "agent",
            requestId = null,
            remote = null,
            roles = listOf("agent-reader"),
        )

    @Test
    fun `start_run is the run's POST, from the mcp host unless one is named, answered with its id`() {
        answers += ApiAnswer(201, mapper.readTree("""{"id": "run-1", "status": "running"}"""))

        val outcome = calls.call("start_run", mapOf("goal" to "bump shared-lib"), agent)

        assertEquals(listOf(ApiCall("POST", "/api/v1/agent-runs", body = mapOf("goal" to "bump shared-lib", "host" to "mcp"))), sent)
        assertEquals(false, outcome.isError, outcome.text)
        assertEquals("run-1", outcome.result?.path("runId")?.asText())
        assertTrue(outcome.text.contains("X-Sdlc-Run-Id"), outcome.text)
    }

    @Test
    fun `record_decision posts to the run named, and answers the trailer to paste`() {
        answers += ApiAnswer(201, mapper.readTree("""{"id": "d-1", "decisionRef": "ref-1", "trailer": "Sdlc-Decision: ref-1"}"""))
        val arguments =
            mapOf(
                "runId" to "run-1",
                "kind" to "act",
                "action" to "open-pr",
                "target" to "Repository:github.com/acme/payments",
                "rationale" to "1 dependent",
                "cites" to "auto",
            )

        val outcome = calls.call("record_decision", arguments, agent)

        assertEquals(listOf(ApiCall("POST", "/api/v1/agent-runs/run-1/decisions", body = arguments - "runId")), sent)
        assertEquals("d-1", outcome.result?.path("decisionId")?.asText())
        assertEquals("ref-1", outcome.result?.path("decisionRef")?.asText())
        assertEquals("Sdlc-Decision: ref-1", outcome.result?.path("trailer")?.asText())
    }

    @Test
    fun `the run the host set on the caller is used when none is named`() {
        answers += ApiAnswer(200, mapper.readTree("""{"id": "run-9", "status": "succeeded"}"""))

        val outcome = calls.call("finish_run", mapOf("status" to "succeeded"), agent.copy(runId = "run-9"))

        assertEquals(listOf(ApiCall("POST", "/api/v1/agent-runs/run-9/finish", body = mapOf("status" to "succeeded"))), sent)
        assertEquals("run-9", outcome.result?.path("runId")?.asText())
        assertEquals("succeeded", outcome.result?.path("status")?.asText())
    }

    @Test
    fun `with no run named or set, the tool is refused before any request`() {
        val outcome = calls.call("finish_run", mapOf("status" to "succeeded"), agent)

        assertTrue(sent.isEmpty())
        assertTrue(outcome.text.startsWith("invalid: "), outcome.text)
        assertTrue("runId" in outcome.text, outcome.text)
    }

    @Test
    fun `a refusal is the API's own, a missing citation as not_found`() {
        answers += ApiAnswer(404, mapper.readTree("""{"error": "nodes not found", "missing": ["Repository:x/y/z"]}"""))

        val outcome =
            calls.call(
                "record_decision",
                mapOf("runId" to "run-1", "kind" to "act", "action" to "a", "target" to "Repository:x/y/z", "rationale" to "r"),
                agent,
            )

        assertTrue(outcome.isError)
        assertTrue(outcome.text.startsWith("not_found: "), outcome.text)
    }

    @Test
    fun `inside a run, the nodes a read tool answered are recorded as consulted`() {
        answers +=
            ApiAnswer(
                200,
                mapper.readTree(
                    """{"node": {"id": "Repository:github.com/acme/payments"}, "owners": [{"team": {"id": "Team:payments-team"}}]}""",
                ),
            )
        answers += ApiAnswer(204, mapper.readTree("{}"))

        val outcome = calls.call("who_owns", mapOf("nodeId" to "Repository:github.com/acme/payments"), agent.copy(runId = "run-1"))

        assertEquals(false, outcome.isError, outcome.text)
        assertEquals(2, sent.size, sent.toString())
        val consulted = sent[1]
        assertEquals("POST", consulted.method)
        assertEquals("/api/v1/agent-runs/run-1/consulted", consulted.path)
        @Suppress("UNCHECKED_CAST")
        val body = consulted.body as Map<String, Any?>
        assertEquals("who_owns", body["query"])
        assertTrue((body["nodeIds"] as List<*>).contains("Team:payments-team"), body.toString())
    }

    @Test
    fun `outside a run nothing more is sent`() {
        calls.call("who_owns", mapOf("nodeId" to "Repository:github.com/acme/payments"), agent)

        assertEquals(1, sent.size)
    }
}
