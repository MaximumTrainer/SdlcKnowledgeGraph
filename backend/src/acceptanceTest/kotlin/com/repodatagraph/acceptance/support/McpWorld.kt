package com.repodatagraph.acceptance.support

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.cucumber.spring.ScenarioScope
import io.modelcontextprotocol.client.McpClient
import io.modelcontextprotocol.client.McpSyncClient
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport
import io.modelcontextprotocol.spec.McpSchema
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * An MCP client of the running application (#31, #97): the SDK's own streamable HTTP client, so the
 * scenarios drive /mcp as Claude Desktop or Cursor would, initialize and all, rather than through
 * hand-written JSON-RPC that could agree with a wrong server.
 *
 * Each call is made as the caller a step names: the suite's principal when [authorization] is null,
 * otherwise the Authorization header given, so a tool call carries the same token a REST request
 * would.
 */
@Component
@ScenarioScope
class McpWorld(
    private val environment: Environment,
    private val objectMapper: ObjectMapper,
) {
    private var tools: List<McpSchema.Tool>? = null
    private var result: McpSchema.CallToolResult? = null

    /** The base URL of the application under test, on the port it was given. */
    fun baseUrl(): String = "http://localhost:${environment.getProperty("local.server.port")}"

    fun listTools(authorization: String? = null): List<McpSchema.Tool> =
        client(authorization).use { client ->
            client.initialize()
            client.listTools().tools().also { tools = it }
        }

    fun call(
        tool: String,
        arguments: String,
        authorization: String? = null,
    ): McpSchema.CallToolResult =
        client(authorization).use { client ->
            client.initialize()
            @Suppress("UNCHECKED_CAST")
            val args = objectMapper.readValue(arguments, Map::class.java) as Map<String, Any?>
            client.callTool(McpSchema.CallToolRequest(tool, args)).also { result = it }
        }

    fun lastTools(): List<McpSchema.Tool> = checkNotNull(tools) { "No tool list has been read yet" }

    fun tool(name: String): McpSchema.Tool = lastTools().firstOrNull { it.name() == name } ?: error("no tool $name in ${names()}")

    fun names(): List<String> = lastTools().map { it.name() }

    fun lastResult(): McpSchema.CallToolResult = checkNotNull(result) { "No tool has been called yet" }

    /** The text the last tool call answered with: the JSON of its result, or its error. */
    fun lastText(): String =
        lastResult()
            .content()
            .filterIsInstance<McpSchema.TextContent>()
            .joinToString("\n") { it.text() }

    /** The structured result of the last call: `{result, citations}`. */
    fun lastStructured(): JsonNode = objectMapper.valueToTree(lastResult().structuredContent())

    /** The tool's input schema as JSON, for the assertions about what the registry put in it. */
    fun schemaOf(name: String): JsonNode = objectMapper.valueToTree(tool(name).inputSchema())

    private fun client(authorization: String?): McpSyncClient {
        val header = authorization ?: com.repodatagraph.support.TestPrincipalConfig.AUTHORIZATION
        val transport =
            HttpClientStreamableHttpTransport
                .builder(baseUrl())
                .endpoint(MCP_PATH)
                .httpRequestCustomizer { builder, _, _, _, _ -> if (header.isNotEmpty()) builder.header(AUTHORIZATION, header) }
                .build()
        return McpClient.sync(transport).requestTimeout(TIMEOUT).build()
    }

    companion object {
        const val MCP_PATH = "/mcp"

        /** Sent with no Authorization header at all: the anonymous reader of a read-only instance. */
        const val ANONYMOUS = ""
        private const val AUTHORIZATION = "Authorization"
        private val TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
