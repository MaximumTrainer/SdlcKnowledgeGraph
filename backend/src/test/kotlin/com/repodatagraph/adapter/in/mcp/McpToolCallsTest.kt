package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Each tool as the API request it stands for (#31 FR7, #97 FR-2): the route, its parameters and body,
 * made as the caller; and the API's answer as the tool's result or error (#31 FR8, #97 FR-3).
 */
class McpToolCallsTest {
    private val mapper = jacksonObjectMapper()
    private val sent = mutableListOf<ApiCall>()
    private val answers = ArrayDeque<ApiAnswer>()
    private val calls =
        McpToolCalls({ call, _ ->
            sent += call
            answers.removeFirstOrNull() ?: ok("{}")
        }, mapper)
    private val caller = McpCaller(authorization = null, subject = "anonymous", kind = "anonymous", requestId = null, remote = null)

    private fun ok(json: String) = ApiAnswer(200, mapper.readTree(json))

    private fun call(
        tool: String,
        vararg arguments: Pair<String, Any?>,
    ): ToolOutcome = calls.call(tool, mapOf(*arguments), caller)

    @Test
    fun `each read tool is the REST read it stands for`() {
        call("find_node", "query" to "pay", "type" to "Repository", "limit" to 5)
        call("resolve_node", "identifier" to "git@github.com:Acme/Payments.git")
        call("get_node", "type" to "Team", "key" to "platform", "asOf" to "2026-09-01T00:00:00Z")
        call("list_edges", "nodeId" to "Team:platform", "direction" to "in", "edgeType" to "OWNED_BY")
        call("traverse", "startId" to "Team:platform", "depth" to 2, "edgeTypes" to listOf("OWNED_BY", "DEPENDS_ON"), "direction" to "both")
        call("blast_radius", "nodeId" to "Repository:github.com/acme/payments", "depth" to 2, "minConfidence" to 0.5)
        call("who_owns", "nodeId" to "CloudResource:aws:arn")
        call("why_deploy_failed", "deploymentId" to "Deployment:a#b#1")

        assertEquals(
            listOf(
                ApiCall("GET", "/api/v1/search", mapOf("q" to "pay", "type" to "Repository", "limit" to "5")),
                ApiCall("GET", "/api/v1/resolve", mapOf("identifier" to "git@github.com:Acme/Payments.git")),
                ApiCall("GET", "/api/v1/nodes/Team/by-key", mapOf("key" to "platform", "asOf" to "2026-09-01T00:00:00Z")),
                ApiCall("GET", "/api/v1/edges", mapOf("nodeId" to "Team:platform", "direction" to "in", "edgeType" to "OWNED_BY")),
                ApiCall(
                    "GET",
                    "/api/v1/graph/neighbourhood",
                    mapOf("nodeId" to "Team:platform", "depth" to "2", "edgeTypes" to "OWNED_BY,DEPENDS_ON", "direction" to "both"),
                ),
                ApiCall(
                    "GET",
                    "/api/v1/graph/impact",
                    mapOf("nodeId" to "Repository:github.com/acme/payments", "depth" to "2", "minConfidence" to "0.5"),
                ),
                ApiCall("GET", "/api/v1/graph/owners", mapOf("nodeId" to "CloudResource:aws:arn")),
                ApiCall("GET", "/api/v1/graph/why-failed", mapOf("deploymentId" to "Deployment:a#b#1")),
            ),
            sent,
        )
    }

    @Test
    fun `the queries sent as a POST carry their body`() {
        call("context_pack", "startId" to "Repository:x", "template" to "change-impact", "budget" to 10)
        call("evaluate_policy", "action" to "rollback", "facts" to listOf("Deployment:x"))

        assertEquals(
            listOf(
                ApiCall(
                    "POST",
                    "/api/v1/context-pack",
                    body =
                        mapOf(
                            "startId" to "Repository:x",
                            "template" to "change-impact",
                            "budget" to 10,
                            // A pack is Markdown for a prompt unless another format is asked for (#79, FR10).
                            "format" to "markdown",
                        ),
                ),
                ApiCall("POST", "/api/v1/policy/evaluate", body = mapOf("action" to "rollback", "facts" to listOf("Deployment:x"))),
            ),
            sent,
        )
    }

    @Test
    fun `describe_ontology is the registry and the persisted queries together`() {
        answers += ok("""{"version": "1.10.0"}""")
        answers += ok("""{"items": [{"name": "whoOwns"}]}""")

        val outcome = call("describe_ontology")

        assertEquals(listOf(ApiCall("GET", "/api/v1/ontology"), ApiCall("GET", "/api/v1/agent/queries")), sent)
        assertFalse(outcome.isError)
        assertEquals(
            "1.10.0",
            outcome.result!!
                .path("ontology")
                .path("version")
                .asText(),
        )
        assertEquals(
            "whoOwns",
            outcome.result!!
                .path("persistedQueries")
                .path("items")[0]
                .path("name")
                .asText(),
        )
    }

    @Test
    fun `an upsert creates the node, as the source it names`() {
        call("upsert_Service", "props" to mapOf("name" to "ledger-api"), "sourceSystem" to "github")

        assertEquals(
            listOf(
                ApiCall(
                    "POST",
                    "/api/v1/nodes/Service",
                    body =
                        mapOf(
                            "props" to mapOf("name" to "ledger-api"),
                            "provenance" to mapOf("sourceSystem" to "github"),
                        ),
                ),
            ),
            sent,
        )
    }

    @Test
    fun `an upsert of a node that exists replaces its properties at the key the API named`() {
        answers += ApiAnswer(409, mapper.readTree("""{"error": "node exists", "existingId": "Service:ledger-api"}"""))
        answers += ok("""{"id": "Service:ledger-api", "key": "ledger-api"}""")

        val outcome = call("upsert_Service", "props" to mapOf("name" to "ledger-api", "tier" to "gold"))

        assertEquals(
            ApiCall(
                "PUT",
                "/api/v1/nodes/Service/by-key",
                mapOf("key" to "ledger-api"),
                mapOf(
                    "props" to mapOf("name" to "ledger-api", "tier" to "gold"),
                ),
            ),
            sent[1],
        )
        assertEquals("ledger-api", outcome.result!!.path("key").asText())
    }

    @ParameterizedTest
    @CsvSource(
        "400, invalid",
        "401, unauthenticated",
        "403, forbidden",
        "404, not_found",
        "409, conflict",
        "429, rate_limited",
        "503, unavailable",
        "500, error",
    )
    fun `an answer that is not a success is a tool error in the API's own words`(
        status: Int,
        prefix: String,
    ) {
        val body = """{"error":"policy denied","policy":"roles","reason":"the role viewer may not create Team"}"""
        answers += ApiAnswer(status, mapper.readTree(body))

        val outcome = call("get_node", "type" to "Team", "key" to "x")

        assertTrue(outcome.isError)
        assertEquals("$prefix: $body", outcome.text)
    }

    @Test
    fun `a tool missing an argument it needs is refused before anything is sent`() {
        val outcome = call("blast_radius")

        assertTrue(outcome.isError)
        assertEquals("invalid: nodeId is required", outcome.text)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a result carries the facts an agent should cite`() {
        answers +=
            ok(
                """{"id": "Team:platform", "type": "Team", "key": "platform",
                   "provenance": {"sourceSystem": "github", "confidence": 1.0}}""",
            )

        val outcome = call("get_node", "type" to "Team", "key" to "platform")

        val structured: JsonNode = mapper.valueToTree(outcome.structured)
        assertEquals("Team:platform", structured.path("result").path("id").asText())
        assertEquals("Team:platform", structured.path("citations")[0].path("id").asText())
        assertEquals("github", structured.path("citations")[0].path("source").asText())
        assertTrue(outcome.text.contains("\"citations\""))
    }
}
