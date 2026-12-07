package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.TextNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentQueryEvent
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.config.AgentProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.util.Base64

/**
 * The MCP `context_pack` tool as a client meets it (#79, FR10): its schema takes anchors, a budget in
 * nodes, tokens or bytes and a format, and a call answers two text blocks, the pack as the API
 * rendered it (Markdown unless another format is asked for) and its manifest as JSON, with the
 * manifest's citations as the result's. The API is a fake here; the request it is sent is held.
 */
class ContextPackToolContractTest {
    private val mapper: ObjectMapper = jacksonObjectMapper()
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val catalog = McpToolCatalog.load(DefaultResourceLoader().getResource(McpToolCatalog.LOCATION), mapper)
    private val sent = mutableListOf<ApiCall>()
    private val markdown =
        "# Context pack (1 anchor, depth 2, asOf current, 61/500 tokens)\n## [n1] Repository github.com/acme/payments  (anchor)\n"
    private val manifest =
        """
        {"included":{"nodes":2,"edges":1,"stubs":0},
         "citations":{"n1":{"id":"Repository:github.com/acme/payments"},"n2":{"id":"Team:payments-team"},
                      "e1":{"id":"OWNED_BY:Repository:github.com/acme/payments>Team:payments-team",
                            "from":"Repository:github.com/acme/payments","type":"OWNED_BY","to":"Team:payments-team"}},
         "packHash":"${"b".repeat(64)}"}
        """.trimIndent()
    private var answer: (ApiCall) -> ApiAnswer = {
        ApiAnswer(
            200,
            TextNode(markdown),
            mapOf(MANIFEST_HEADER to Base64.getEncoder().encodeToString(manifest.toByteArray())),
        )
    }
    private val endpoint =
        McpEndpoint(
            catalog = catalog,
            calls = McpToolCalls({ call, _ -> answer(call.also { sent += it }) }, mapper),
            limiter = AgentRateLimiter(AgentProperties()),
            audit = NoAudit,
            objectMapper = mapper,
            version = "test",
            callerOf = { McpCaller("Bearer t", "copilot", "agent", "r-1", "10.0.0.1") },
        )

    private fun rpc(
        method: String,
        params: Any,
    ): JsonNode {
        val request = MockHttpServletRequest("POST", McpEndpoint.PATH)
        request.contentType = "application/json"
        request.addHeader("Accept", "application/json, text/event-stream")
        request.addHeader("MCP-Protocol-Version", "2025-06-18")
        request.setContent(mapper.writeValueAsBytes(mapOf("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params)))
        val response = MockHttpServletResponse()
        endpoint.servlet.service(request, response)
        return mapper.readTree(response.contentAsString).path("result")
    }

    private fun schema(): JsonNode =
        rpc("tools/list", emptyMap<String, Any>())
            .path("tools")
            .first { it.path("name").asText() == "context_pack" }
            .path("inputSchema")

    private fun call(arguments: Map<String, Any?>): JsonNode = rpc("tools/call", mapOf("name" to "context_pack", "arguments" to arguments))

    @Test
    fun `the schema takes anchors or a template, a budget in nodes, tokens or bytes, and a format`() {
        val properties = schema().path("properties")

        assertEquals("array", properties.path("anchors").path("type").asText())
        assertEquals(10, properties.path("anchors").path("maxItems").asInt())
        assertEquals(registry.templates.map { it.name }, properties.path("template").path("enum").map { it.asText() })
        val budget = properties.path("budget")
        assertEquals("object", budget.path("type").asText())
        assertEquals(
            listOf("maxTokens", "maxBytes", "maxNodes"),
            budget
                .path("properties")
                .fieldNames()
                .asSequence()
                .toList(),
        )
        assertEquals(listOf("markdown", "jsonld", "json"), properties.path("format").path("enum").map { it.asText() })
        assertEquals("boolean", properties.path("includeImpact").path("type").asText())
        assertEquals(1, properties.path("depth").path("minimum").asInt())
        assertEquals(3, properties.path("depth").path("maximum").asInt())
        assertTrue(schema().path("required").isMissingNode, "neither anchors nor a template is required on its own")
    }

    @Test
    fun `a call is the REST request, Markdown unless another format is asked for`() {
        call(mapOf("anchors" to listOf("github.com/acme/payments"), "budget" to mapOf("maxTokens" to 500), "includeImpact" to true))

        val request = sent.single()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/context-pack", request.path)
        assertEquals(
            mapOf(
                "anchors" to listOf("github.com/acme/payments"),
                "budget" to mapOf("maxTokens" to 500),
                "includeImpact" to true,
                "format" to "markdown",
            ),
            request.body,
        )
    }

    @Test
    fun `the answer is two text blocks - the pack, then its manifest - and the manifest's citations`() {
        val result = call(mapOf("anchors" to listOf("github.com/acme/payments"), "budget" to mapOf("maxTokens" to 500)))

        assertFalse(result.path("isError").asBoolean())
        val texts = result.path("content").map { it.path("text").asText() }
        assertEquals(2, texts.size)
        assertEquals(markdown, texts[0])
        assertEquals("b".repeat(64), mapper.readTree(texts[1]).path("packHash").asText())
        val cited = result.path("structuredContent").path("citations").map { it.path("id").asText() }
        assertTrue("Team:payments-team" in cited, cited.toString())
        assertTrue("OWNED_BY:Repository:github.com/acme/payments>Team:payments-team" in cited, cited.toString())
        assertEquals(
            "b".repeat(64),
            result
                .path("structuredContent")
                .path("result")
                .path("manifest")
                .path("packHash")
                .asText(),
        )
    }

    @Test
    fun `a pack asked for as JSON is answered as the JSON tools answer, its manifest inside it`() {
        answer = { ApiAnswer(200, mapper.readTree("""{"nodes":[{"id":"Team:payments-team","cite":"n1"}],"manifest":{"candidates":1}}""")) }

        val result = call(mapOf("startId" to "Repository:github.com/acme/payments", "template" to "change-impact", "format" to "json"))

        assertEquals(1, result.path("content").size())
        assertEquals("json", sent.single().body.let { (it as Map<*, *>)["format"] })
        assertEquals(
            1,
            result
                .path("structuredContent")
                .path("result")
                .path("manifest")
                .path("candidates")
                .asInt(),
        )
    }

    @Test
    fun `a refusal is a tool error in the API's words`() {
        answer = { ApiAnswer(400, mapper.readTree("""{"error":"maxTokens must be at most 8000","field":"budget.maxTokens"}""")) }

        val result = call(mapOf("anchors" to listOf("github.com/acme/payments"), "budget" to mapOf("maxTokens" to 50000)))

        assertTrue(result.path("isError").asBoolean())
        assertTrue(
            result
                .path("content")
                .first()
                .path("text")
                .asText()
                .startsWith("invalid: "),
        )
    }

    @Test
    fun `find_node tells an agent what to do with what it found`() {
        answer = { ApiAnswer(200, mapper.readTree("""{"items":[{"id":"Repository:github.com/acme/payments"}]}""")) }

        val result = rpc("tools/call", mapOf("name" to "find_node", "arguments" to mapOf("query" to "payments")))

        assertTrue(
            result
                .path("structuredContent")
                .path("hint")
                .asText()
                .contains("context_pack"),
            result.toString(),
        )
    }

    private object NoAudit : AgentQueryAudit {
        override fun record(event: AgentQueryEvent) = Unit
    }

    private companion object {
        const val MANIFEST_HEADER = "X-Sdlc-Context-Manifest"
    }
}
