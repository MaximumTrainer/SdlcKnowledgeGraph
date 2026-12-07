package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `propose_fact` (#74, FR10): the agent's way to put a fact it found in front of a curator, as the
 * REST request `POST /api/v1/proposals` it stands for, answered `{proposalId, status}`. A proposal the
 * queue already holds, or one a curator rejected, is a tool error starting `duplicate`, naming the
 * proposal, so the agent stops rather than retrying; and only a caller holding agent-curator is
 * offered the tool or may call it.
 */
class ProposeFactToolTest {
    private val mapper = jacksonObjectMapper()
    private val sent = mutableListOf<ApiCall>()
    private var answer = ApiAnswer(201, mapper.readTree("""{"id": "p-1", "status": "pending"}"""))
    private val calls =
        McpToolCalls({ call, _ ->
            sent += call
            answer
        }, mapper)
    private val curator =
        McpCaller(
            authorization = "Bearer t",
            subject = "copilot",
            kind = "agent",
            requestId = null,
            remote = null,
            roles = listOf("agent-curator"),
        )

    private val arguments =
        mapOf(
            "kind" to "edge",
            "payload" to
                mapOf(
                    "type" to "DEPENDS_ON",
                    "fromId" to "Repository:github.com/acme/payments",
                    "toId" to "Repository:github.com/acme/shared-lib",
                    "props" to mapOf("kind" to "library"),
                ),
            "confidence" to 0.9,
            "rationale" to "declared in build.gradle.kts line 42",
            "evidence" to listOf("build.gradle.kts:42"),
        )

    @Test
    fun `the tool is the proposal's POST, its arguments the body`() {
        val outcome = calls.call("propose_fact", arguments, curator)

        assertEquals(listOf(ApiCall("POST", "/api/v1/proposals", body = arguments)), sent)
        assertEquals(false, outcome.isError, outcome.text)
        assertEquals("p-1", outcome.result?.path("proposalId")?.asText())
        assertEquals("pending", outcome.result?.path("status")?.asText())
    }

    @Test
    fun `force is passed as the query parameter the API reads`() {
        calls.call("propose_fact", arguments + ("force" to true), curator)

        assertEquals(listOf(ApiCall("POST", "/api/v1/proposals", mapOf("force" to "true"), arguments)), sent)
    }

    @Test
    fun `a duplicate is an error the agent can stop on, naming the proposal`() {
        answer = ApiAnswer(409, mapper.readTree("""{"error": "proposal exists", "existingId": "p-0"}"""))

        val outcome = calls.call("propose_fact", arguments, curator)

        assertTrue(outcome.isError)
        assertTrue(outcome.text.startsWith("duplicate: proposal exists"), outcome.text)
        assertTrue("p-0" in outcome.text, outcome.text)
        assertEquals("duplicate", outcome.outcome)
    }

    @Test
    fun `a rejection's tombstone is a duplicate too, with the curator's reason`() {
        answer = ApiAnswer(409, mapper.readTree("""{"error": "previously rejected", "proposalId": "p-0", "reason": "vendored"}"""))

        val outcome = calls.call("propose_fact", arguments, curator)

        assertTrue(outcome.text.startsWith("duplicate: previously rejected"), outcome.text)
        assertTrue("vendored" in outcome.text && "p-0" in outcome.text, outcome.text)
    }

    @Test
    fun `an invalid proposal is refused in the API's own words`() {
        answer = ApiAnswer(400, mapper.readTree("""{"error": "edge not allowed", "allowed": []}"""))

        val outcome = calls.call("propose_fact", arguments, curator)

        assertTrue(outcome.text.startsWith("invalid: "), outcome.text)
    }

    @Test
    fun `a caller without agent-curator is refused before any request`() {
        val reader = curator.copy(roles = listOf("agent-reader"))

        val outcome = calls.call("propose_fact", arguments, reader)

        assertTrue(sent.isEmpty())
        assertTrue(outcome.isError)
        assertTrue(outcome.text.startsWith("forbidden: "), outcome.text)
        assertTrue("agent-curator" in outcome.text, outcome.text)
    }

    @Test
    fun `the tool is offered only to a caller holding agent-curator`() {
        val tool = McpTool("propose_fact", "t", "d", emptyMap(), requiresRole = "agent-curator")

        assertTrue(tool.offeredTo(curator))
        assertEquals(false, tool.offeredTo(curator.copy(roles = listOf("viewer"))))
        assertEquals(false, tool.offeredTo(curator.copy(roles = null)))
        assertTrue(McpTool("get_node", "t", "d", emptyMap()).offeredTo(curator.copy(roles = null)))
    }
}
