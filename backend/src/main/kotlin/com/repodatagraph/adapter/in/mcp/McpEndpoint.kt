package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentQueryEvent
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper
import io.modelcontextprotocol.server.McpServer
import io.modelcontextprotocol.server.McpStatelessServerFeatures
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport
import io.modelcontextprotocol.spec.McpSchema
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import java.util.concurrent.ConcurrentHashMap

/**
 * The MCP server (#31, #97, ADR-0021): JSON-RPC over the streamable HTTP transport, stateless, at
 * [PATH] in the API's own process, served by the Model Context Protocol Java SDK's servlet.
 *
 * The tools are the generated manifest ([McpToolCatalog]). Each call is rate limited per caller,
 * made as the REST request it stands for ([McpToolCalls]) and recorded ([AgentQueryAudit]); its
 * result is the API's answer with the citations an agent should give, or the API's refusal in its
 * own words as a tool error. Stateless, so any instance answers any call and nothing is kept between
 * them: no session, no stream to resume.
 */
class McpEndpoint(
    private val catalog: McpToolCatalog,
    private val calls: McpToolCalls,
    private val limiter: AgentRateLimiter,
    private val audit: AgentQueryAudit,
    private val objectMapper: ObjectMapper,
    private val version: String,
    private val callerOf: (HttpServletRequest) -> McpCaller,
) {
    private val jsonMapper = JacksonMcpJsonMapper(objectMapper)

    /** The roles some tool needs (#74): a caller is served the tools the ones it holds open to it. */
    private val gatingRoles = catalog.tools.mapNotNull { it.requiresRole }.toSet()

    /**
     * One stateless server per set of gating roles a caller holds, each listing only the tools those
     * roles open, so a tool a caller may not call is not offered to it. Built when first needed; with
     * one gating role there are at most two.
     */
    private val servers = ConcurrentHashMap<Set<String>, HttpServletStatelessServerTransport>()

    private val build: (Set<String>) -> HttpServletStatelessServerTransport = { held ->
        val transport =
            HttpServletStatelessServerTransport
                .builder()
                .jsonMapper(jsonMapper)
                .messageEndpoint(PATH)
                .contextExtractor { request -> McpTransportContext.create(mapOf(CALLER to callerOf(request))) }
                .build()
        McpServer
            .sync(transport)
            .serverInfo(NAME, version)
            .instructions(INSTRUCTIONS)
            .capabilities(
                McpSchema.ServerCapabilities
                    .builder()
                    .tools(false)
                    .build(),
            ).tools(catalog.tools.filter { it.requiresRole == null || it.requiresRole in held }.map { specification(it, objectMapper) })
            .immediateExecution(true)
            .build()
        transport
    }

    /** The servlet to register at [PATH]: each request is served by the server for its caller's roles. */
    val servlet: HttpServlet =
        object : HttpServlet() {
            override fun service(
                request: ServletRequest,
                response: ServletResponse,
            ) {
                val caller = callerOf(request as HttpServletRequest)
                val held =
                    caller.roles
                        .orEmpty()
                        .filter { it in gatingRoles }
                        .toSet()
                servers.computeIfAbsent(held, build).service(request, response)
            }
        }

    private fun specification(
        tool: McpTool,
        objectMapper: ObjectMapper,
    ): McpStatelessServerFeatures.SyncToolSpecification {
        val annotations = tool.annotations
        val described =
            McpSchema.Tool
                .builder()
                .name(tool.name)
                .title(tool.title)
                .description(tool.description)
                .inputSchema(jsonMapper, objectMapper.writeValueAsString(tool.inputSchema))
                .annotations(
                    McpSchema.ToolAnnotations(
                        tool.title,
                        annotations["readOnlyHint"] as? Boolean,
                        annotations["destructiveHint"] as? Boolean,
                        annotations["idempotentHint"] as? Boolean,
                        annotations["openWorldHint"] as? Boolean,
                        null,
                    ),
                ).build()
        return McpStatelessServerFeatures.SyncToolSpecification(described) { context, request ->
            handle(tool.name, context.get(CALLER) as McpCaller, request.arguments().orEmpty())
        }
    }

    private fun handle(
        tool: String,
        caller: McpCaller,
        arguments: Map<String, Any?>,
    ): McpSchema.CallToolResult {
        val started = System.nanoTime()
        val wait = limiter.acquire(caller.limiterKey)
        val outcome =
            if (wait != null) {
                ToolOutcome(
                    isError = true,
                    text = """rate_limited: {"error":"rate_limited","retryAfterSeconds":${wait.seconds}}""",
                    outcome = "rate_limited",
                )
            } else {
                calls.call(tool, arguments, caller)
            }
        audit.record(
            AgentQueryEvent(
                surface = SURFACE,
                name = tool,
                persistedQueryId = null,
                subject = caller.subject,
                kind = caller.kind,
                outcome = outcome.outcome,
                durationMs = (System.nanoTime() - started) / NANOS_PER_MILLI,
                requestId = caller.requestId,
            ),
        )
        val result =
            McpSchema.CallToolResult
                .builder()
                .addTextContent(outcome.text)
                .apply { outcome.more.forEach { addTextContent(it) } }
                .isError(outcome.isError)
        outcome.structured?.let { result.structuredContent(it) }
        return result.build()
    }

    companion object {
        const val PATH = "/mcp"
        const val NAME = "sdlc-knowledge-graph"
        private const val SURFACE = "mcp"
        private const val CALLER = "sdlc.caller"
        private const val NANOS_PER_MILLI = 1_000_000L

        private val INSTRUCTIONS =
            """
            The SDLC Knowledge Graph: repositories, services, teams, pipelines, deployments, cloud resources, changes
            and incidents, and the typed edges between them, each with the source that stated it and how sure it is.
            Call describe_ontology first to learn the node types, edge types and templates. Every node has an id of
            the form Type:key (Repository:github.com/acme/payments); resolve_node turns a URL, ARN, git remote or
            ticket number into one, and find_node searches by name. context_pack writes the nodes around one or more
            anchors as cited Markdown cut to a token budget, ready for a prompt: quote its [n1] and [e1] ids. Every
            result carries citations: cite the ids, sources and confidences you relied on. A refusal comes back as a tool error in the API's own words:
            forbidden means the policy or your role refused it, invalid names the fields at fault.
            """.trimIndent().replace("\n", " ")
    }
}
