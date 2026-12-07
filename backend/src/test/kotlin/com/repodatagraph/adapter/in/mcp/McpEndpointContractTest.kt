package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentQueryEvent
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.config.AgentProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/**
 * The MCP endpoint as a client meets it (#31, #97): JSON-RPC over streamable HTTP, stateless, served
 * by the SDK's servlet. Each tool call is the API request it stands for, sent through [GraphApi]; here
 * a fake answers, so what is held is the protocol and the mapping of the API's answers onto tool
 * results, not the API.
 */
class McpEndpointContractTest {
    private val mapper: ObjectMapper = jacksonObjectMapper()
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val catalog = McpToolCatalog.load(DefaultResourceLoader().getResource(McpToolCatalog.LOCATION), mapper)
    private val sent = mutableListOf<Pair<ApiCall, McpCaller>>()
    private var answer: (ApiCall) -> ApiAnswer = { ApiAnswer(200, mapper.readTree("""{"id": "Team:platform"}""")) }
    private val api =
        GraphApi { call, caller ->
            sent += call to caller
            answer(call)
        }
    private val audit = RecordingAudit()
    private var caller = McpCaller(authorization = "Bearer t", subject = "copilot", kind = "agent", requestId = "r-1", remote = "10.0.0.1")
    private val endpoint =
        McpEndpoint(
            catalog = catalog,
            calls = McpToolCalls(api, mapper),
            limiter = AgentRateLimiter(AgentProperties()),
            audit = audit,
            objectMapper = mapper,
            version = "test",
            callerOf = { caller },
        )

    private fun rpc(
        method: String,
        params: Any = emptyMap<String, Any>(),
        accept: String = "application/json, text/event-stream",
    ): Pair<Int, JsonNode> {
        val request = MockHttpServletRequest("POST", McpEndpoint.PATH)
        request.contentType = "application/json"
        request.addHeader("Accept", accept)
        request.addHeader("MCP-Protocol-Version", "2025-06-18")
        request.setContent(mapper.writeValueAsBytes(mapOf("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params)))
        val response = MockHttpServletResponse()
        endpoint.servlet.service(request, response)
        val body = response.contentAsString
        return response.status to (if (body.isBlank()) mapper.nullNode() else mapper.readTree(body))
    }

    private fun call(
        tool: String,
        arguments: Map<String, Any?>,
    ): JsonNode = rpc("tools/call", mapOf("name" to tool, "arguments" to arguments)).second.path("result")

    @Test
    fun `initialize names the server and offers tools`() {
        val (status, body) =
            rpc(
                "initialize",
                mapOf(
                    "protocolVersion" to "2025-06-18",
                    "capabilities" to emptyMap<String, Any>(),
                    "clientInfo" to mapOf("name" to "test", "version" to "1"),
                ),
            )
        assertEquals(200, status)
        assertEquals(
            "sdlc-knowledge-graph",
            body
                .path("result")
                .path("serverInfo")
                .path("name")
                .asText(),
        )
        assertTrue(body.path("result").path("capabilities").has("tools"))
        assertTrue(
            body
                .path("result")
                .path("instructions")
                .asText()
                .contains("Type:key"),
        )
    }

    @Test
    fun `the tool list is the generated manifest, schemas and all`() {
        val tools = rpc("tools/list").second.path("result").path("tools")
        assertEquals(catalog.tools.filter { it.requiresRole == null }.map { it.name }, tools.map { it.path("name").asText() })
        val upsert = tools.first { it.path("name").asText() == "upsert_Service" }
        assertEquals("object", upsert.path("inputSchema").path("type").asText())
        assertEquals(
            listOf("name"),
            upsert
                .path("inputSchema")
                .path("properties")
                .path("props")
                .path("required")
                .map { it.asText() },
        )
        val read = tools.first { it.path("name").asText() == "get_node" }
        assertEquals(true, read.path("annotations").path("readOnlyHint").asBoolean())
        assertEquals(
            registry.allNodeTypes().map { it.name },
            read
                .path("inputSchema")
                .path("properties")
                .path("type")
                .path("enum")
                .map { it.asText() },
        )
    }

    @Test
    fun `propose_fact is listed only to a caller holding agent-curator (#74)`() {
        fun listed() =
            rpc("tools/list")
                .second
                .path("result")
                .path("tools")
                .map { it.path("name").asText() }

        assertTrue("propose_fact" !in listed())
        caller = caller.copy(roles = listOf("agent-curator"))
        assertEquals(catalog.tools.map { it.name }, listed())
    }

    @Test
    fun `a read tool is the REST read it stands for, made as the caller`() {
        val result = call("get_node", mapOf("type" to "Team", "key" to "platform"))

        assertEquals(false, result.path("isError").asBoolean(false))
        val (request, by) = sent.single()
        assertEquals(ApiCall("GET", "/api/v1/nodes/Team/by-key", mapOf("key" to "platform")), request)
        assertEquals(caller, by)
        assertEquals(
            "Team:platform",
            result
                .path("structuredContent")
                .path("result")
                .path("id")
                .asText(),
        )
        assertEquals("get_node", audit.recorded.single().first)
    }

    @Test
    fun `a policy refusal reaches the agent in the API's own words`() {
        val refusal = """{"error":"policy denied","policy":"sensitivity","reason":"ServicePrincipal is restricted"}"""
        answer = { ApiAnswer(403, mapper.readTree(refusal)) }

        val result = call("get_node", mapOf("type" to "ServicePrincipal", "key" to "bot"))

        assertEquals(true, result.path("isError").asBoolean())
        val text =
            result
                .path("content")
                .first()
                .path("text")
                .asText()
        assertTrue(text.startsWith("forbidden: "), text)
        assertEquals(mapper.readTree(refusal), mapper.readTree(text.removePrefix("forbidden: ")))
    }

    @Test
    fun `an invalid write names each field the registry refused`() {
        answer = { ApiAnswer(400, mapper.readTree("""{"errors":[{"field":"defaultBranch","message":"defaultBranch is required"}]}""")) }

        val result = call("upsert_Repository", mapOf("props" to mapOf("url" to "https://github.com/acme/ledger")))

        assertEquals(true, result.path("isError").asBoolean())
        val text =
            result
                .path("content")
                .first()
                .path("text")
                .asText()
        assertTrue(text.startsWith("invalid: "), text)
        assertTrue("defaultBranch is required" in text, text)
    }

    @Test
    fun `a tool the manifest does not list is a protocol error, not a call`() {
        val (_, body) = rpc("tools/call", mapOf("name" to "drop_everything", "arguments" to emptyMap<String, Any>()))

        assertTrue(body.has("error") || body.path("result").path("isError").asBoolean(), body.toString())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a client that does not accept both content types is refused`() {
        val (status, _) = rpc("tools/list", accept = "application/json")

        assertEquals(400, status)
    }

    private class RecordingAudit : AgentQueryAudit {
        val recorded = mutableListOf<Pair<String, String>>()

        override fun record(event: AgentQueryEvent) {
            recorded += event.name to event.outcome
        }
    }
}
