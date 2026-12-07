package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.model.ConsultedIds
import java.util.Base64

/**
 * What a tool call came to (#31 FR8, #97 FR-3): the result an agent reads, with the citations it
 * should give, or an error in the API's own words.
 *
 * [text] is what every MCP client shows: the JSON of [structured] on success, and on failure the
 * refusal's kind, a colon and the API's body exactly as it wrote it, so an agent reads the same
 * `policy denied` or `defaultBranch is required` a REST client would.
 */
data class ToolOutcome(
    val isError: Boolean,
    val text: String,
    val result: JsonNode? = null,
    val structured: Map<String, Any?>? = null,
    /** The kind of refusal ([McpToolCalls.kindOf]), or `ok`. */
    val outcome: String = if (isError) "error" else "ok",
    /** Text blocks after [text]: a rendered context pack's manifest, as JSON (#79). */
    val more: List<String> = emptyList(),
)

/**
 * Each tool as the REST request it stands for (#31 FR7, #97 FR-2, ADR-0021), made through [api] as the
 * caller, so the API decides it exactly as it decides that request: the same scopes, roles, policy,
 * redaction and read-only guard, and the same refusals.
 *
 * An upsert is a create, and when the API answers that the node exists, a replacement of its
 * properties at the key the API named: one tool for both, as an agent asking for a node to be in a
 * state does not know, and should not have to, whether it is there yet.
 */
@Suppress("TooManyFunctions") // One per kind of tool answer, and the call that picks among them.
class McpToolCalls(
    private val api: GraphApi,
    private val objectMapper: ObjectMapper,
) {
    fun call(
        tool: String,
        arguments: Map<String, Any?>,
        caller: McpCaller,
    ): ToolOutcome {
        val read = READS[tool]
        val missing =
            read?.required?.firstOrNull { blank(arguments[it]) }
                ?: "props".takeIf { tool.startsWith(UPSERT) && arguments["props"] !is Map<*, *> }
        val request = read?.request(arguments)
        return when {
            missing != null -> refused("$missing is required")
            tool == PROPOSE_FACT -> propose(arguments, caller)
            tool in RUN_TOOLS -> runTool(tool, arguments, caller)
            tool == DESCRIBE -> describe(caller)
            tool.startsWith(UPSERT) && TYPE.matches(tool.removePrefix(UPSERT)) -> upsert(tool.removePrefix(UPSERT), arguments, caller)
            request != null -> read(tool, request, caller)
            else -> refused("no tool named $tool")
        }
    }

    /** A read tool's request made, and its answer read as that tool's. */
    private fun read(
        tool: String,
        request: ApiCall,
        caller: McpCaller,
    ): ToolOutcome {
        val answer = api.call(request, caller)
        return when (tool) {
            CONTEXT_PACK -> consulted(tool, pack(answer), caller)
            WATCH_CHANGES -> changes(answer)
            else -> consulted(tool, answer(answer, hint = HINTS[tool]), caller)
        }
    }

    /**
     * Inside a run (#78 FR3), the nodes a read tool answered are recorded as consulted by it, a context
     * pack's `[nN]` citations as the node ids they stand for (ADR-0022). The answer stands whatever the
     * ledger makes of it.
     */
    private fun consulted(
        tool: String,
        outcome: ToolOutcome,
        caller: McpCaller,
    ): ToolOutcome {
        val run = caller.runId
        val ids =
            (outcome.structured?.get("citations") as? List<*>)
                .orEmpty()
                .mapNotNull { (it as? Citation)?.id }
                .filter(ConsultedIds::isNodeId)
                .distinct()
        if (run != null && !outcome.isError && ids.isNotEmpty()) {
            api.call(ApiCall("POST", "$AGENT_RUNS/$run/consulted", body = mapOf("nodeIds" to ids, "query" to tool)), caller)
        }
        return outcome
    }

    /**
     * The ledger's tools (#78 FR9): `start_run`, `record_decision` and `finish_run`, each the REST request
     * it stands for. The run is the one named, or the one the host set on the session.
     */
    private fun runTool(
        tool: String,
        arguments: Map<String, Any?>,
        caller: McpCaller,
    ): ToolOutcome {
        val run = text(arguments["runId"]) ?: caller.runId
        val body = arguments - "runId"
        return when {
            tool == START_RUN -> startRun(arguments, caller)
            run == null -> refused("runId is required: name the run, or set $RUN_HEADER")
            tool == RECORD_DECISION -> recorded(api.call(ApiCall("POST", "$AGENT_RUNS/$run/decisions", body = body), caller))
            else -> finished(api.call(ApiCall("POST", "$AGENT_RUNS/$run/finish", body = body.body("status")), caller))
        }
    }

    /** A decision recorded, answered with its ids and the trailer to paste. */
    private fun recorded(answer: ApiAnswer): ToolOutcome {
        if (!answer.ok) return failure(answer)
        val result = objectMapper.createObjectNode()
        result.put("decisionId", answer.body.path("id").asText())
        result.put("decisionRef", answer.body.path("decisionRef").asText())
        result.put("trailer", answer.body.path("trailer").asText())
        return success(result, TRAILER_HINT)
    }

    private fun finished(answer: ApiAnswer): ToolOutcome {
        if (!answer.ok) return failure(answer)
        val result = objectMapper.createObjectNode()
        result.put("runId", answer.body.path("id").asText())
        result.put("status", answer.body.path("status").asText())
        return success(result)
    }

    private fun startRun(
        arguments: Map<String, Any?>,
        caller: McpCaller,
    ): ToolOutcome {
        val body = linkedMapOf<String, Any?>("goal" to arguments["goal"], "host" to (text(arguments["host"]) ?: MCP_HOST))
        arguments["externalRef"]?.let { body["externalRef"] = it }
        val answer = api.call(ApiCall("POST", AGENT_RUNS, body = body), caller)
        if (!answer.ok) return failure(answer)
        val result = objectMapper.createObjectNode()
        val id = answer.body.path("id").asText()
        result.put("runId", id)
        result.put("status", answer.body.path("status").asText())
        return success(
            result,
            "Pass runId $id to record_decision and finish_run, or have your host send $RUN_HEADER: $id on this session, " +
                "so what your read tools answer is recorded as consulted and record_decision can cite it with cites \"auto\".",
        )
    }

    /** The ontology and the persisted queries together: everything an agent needs to know what to ask. */
    private fun describe(caller: McpCaller): ToolOutcome {
        val ontology = api.call(ApiCall("GET", "/api/v1/ontology"), caller)
        val queries = if (ontology.ok) api.call(ApiCall("GET", "/api/v1/agent/queries"), caller) else ontology
        if (!queries.ok) return failure(queries)
        val described = objectMapper.createObjectNode()
        described.set<JsonNode>("ontology", ontology.body)
        described.set<JsonNode>("persistedQueries", queries.body)
        return success(described)
    }

    private fun upsert(
        type: String,
        arguments: Map<String, Any?>,
        caller: McpCaller,
    ): ToolOutcome {
        val body = linkedMapOf<String, Any?>("props" to arguments["props"])
        text(arguments["sourceSystem"])?.let { body["provenance"] = mapOf("sourceSystem" to it) }
        val created = api.call(ApiCall("POST", "/api/v1/nodes/$type", body = body), caller)
        val existing =
            created.body
                .path("existingId")
                .takeIf { created.status == CONFLICT && it.isTextual }
                ?.asText()
        val answered =
            existing?.let { api.call(ApiCall("PUT", "/api/v1/nodes/$type/by-key", mapOf("key" to it.substringAfter(':')), body), caller) }
        return answer(answered ?: created)
    }

    /**
     * A fact proposed for a curator (#74, FR10), as `POST /api/v1/proposals`, answered with the
     * proposal's id and status. A proposal of a fact the queue holds, or one a curator rejected, is
     * `duplicate`, so the agent stops rather than proposing it again; only an agent-curator may call it.
     */
    private fun propose(
        arguments: Map<String, Any?>,
        caller: McpCaller,
    ): ToolOutcome {
        if (!caller.roles.orEmpty().contains(PROPOSER_ROLE)) {
            val message = "$PROPOSE_FACT needs the role $PROPOSER_ROLE"
            return ToolOutcome(true, "$FORBIDDEN: $message", objectMapper.valueToTree(mapOf("error" to message)), outcome = FORBIDDEN)
        }
        val force = arguments["force"] == true || arguments["force"] == "true"
        val query = if (force) mapOf("force" to "true") else emptyMap()
        val answer = api.call(ApiCall("POST", PROPOSALS, query, arguments - "force"), caller)
        return when {
            answer.status == CONFLICT -> {
                val text = "$DUPLICATE: ${answer.body.path("error").asText()} ${objectMapper.writeValueAsString(answer.body)}"
                ToolOutcome(true, text, answer.body, outcome = DUPLICATE)
            }
            !answer.ok -> failure(answer)
            else -> {
                val result = objectMapper.createObjectNode()
                result.put("proposalId", answer.body.path("id").asText())
                result.put("status", answer.body.path("status").asText())
                success(result)
            }
        }
    }

    private fun answer(
        answer: ApiAnswer,
        hint: String? = null,
    ): ToolOutcome = if (answer.ok) success(answer.body, hint) else failure(answer)

    private fun success(
        result: JsonNode,
        hint: String? = null,
    ): ToolOutcome {
        val structured = linkedMapOf<String, Any?>("result" to result, "citations" to Citations.of(result))
        hint?.let { structured["hint"] = it }
        return ToolOutcome(false, objectMapper.writeValueAsString(structured), result, structured)
    }

    /**
     * A context pack (#79, FR10): one written for a prompt is answered as it was written, then its
     * manifest as JSON, the citations being the manifest's; one asked for as JSON as any JSON answer,
     * the manifest inside it.
     */
    private fun pack(answer: ApiAnswer): ToolOutcome {
        val header = answer.headers[MANIFEST_HEADER]
        val inline = answer.body.isObject && answer.body.has("manifest")
        if (!answer.ok || header == null || inline) return answer(answer)
        val manifest = objectMapper.readTree(Base64.getDecoder().decode(header))
        val result = objectMapper.createObjectNode().set<JsonNode>("manifest", manifest)
        val structured = linkedMapOf<String, Any?>("result" to result, "citations" to Citations.of(manifest.path("citations")))
        val text = if (answer.body.isTextual) answer.body.asText() else objectMapper.writeValueAsString(answer.body)
        return ToolOutcome(false, text, result, structured, more = listOf(objectMapper.writeValueAsString(manifest)))
    }

    /**
     * A page of the change feed (#76, FR8), answered as the events and the cursor to ask from next; a
     * cursor older than the log as `cursor_expired`, naming the sequence to resync from.
     */
    private fun changes(answer: ApiAnswer): ToolOutcome =
        when {
            answer.status == GONE -> cursorExpired(answer)
            !answer.ok -> failure(answer)
            else -> {
                val page = objectMapper.createObjectNode()
                page.set<JsonNode>("events", answer.body.path("items"))
                listOf("nextCursor", "latestSequence", "oldestSequence", "truncatedByPolicy").forEach { field ->
                    answer.body.get(field)?.let { page.set<JsonNode>(field, it) }
                }
                success(page)
            }
        }

    private fun cursorExpired(answer: ApiAnswer): ToolOutcome {
        val oldest = answer.body.path("oldestSequence").asLong()
        val text =
            "$CURSOR_EXPIRED: resync from $oldest - the changes before it are no longer kept, so read the nodes you " +
                "follow again, then watch from nextCursor of a call without a cursor"
        return ToolOutcome(true, text, answer.body, outcome = CURSOR_EXPIRED)
    }

    private fun failure(answer: ApiAnswer): ToolOutcome {
        val kind = kindOf(answer.status)
        return ToolOutcome(true, "$kind: ${objectMapper.writeValueAsString(answer.body)}", answer.body, outcome = kind)
    }

    /** Refused before any request was made, as the API would have refused it. */
    private fun refused(message: String): ToolOutcome =
        ToolOutcome(true, "$INVALID: $message", objectMapper.valueToTree(mapOf("error" to message)), outcome = INVALID)

    /**
     * A read tool as its REST request: the arguments it cannot do without, and how the rest become the
     * request's query parameters or body.
     */
    private class Read(
        val required: List<String>,
        val request: (Map<String, Any?>) -> ApiCall?,
    )

    companion object {
        private const val UPSERT = "upsert_"
        private const val DESCRIBE = "describe_ontology"
        private const val CONTEXT_PACK = "context_pack"
        private const val MANIFEST_HEADER = "X-Sdlc-Context-Manifest"

        /** The budget of a pack an agent asks for without one: enough for a prompt's context, well inside the cap. */
        private const val DEFAULT_PACK_TOKENS = 2000

        /** What `context_pack` passes on to `POST /api/v1/context-pack` as given; `format` is Markdown unless named. */
        private val PACK_FIELDS =
            listOf(
                "startId",
                "template",
                "anchors",
                "depth",
                "direction",
                "edgeTypes",
                "nodeTypes",
                "minConfidence",
                "budget",
                "include",
                "includeImpact",
                "asOf",
            )

        /** What a tool's answer suggests an agent do next. */
        private val HINTS =
            mapOf(
                "find_node" to
                    "To give a model what it needs about these nodes, call context_pack with their ids as anchors " +
                    "and a budget in tokens: a cited Markdown pack of them and their neighbours, cut to fit.",
            )
        private const val INVALID = "invalid"
        private const val FORBIDDEN = "forbidden"
        private const val DUPLICATE = "duplicate"
        const val PROPOSE_FACT = "propose_fact"
        const val PROPOSER_ROLE = "agent-curator"
        private const val PROPOSALS = "/api/v1/proposals"
        private const val CONFLICT = 409
        private const val GONE = 410
        private const val WATCH_CHANGES = "watch_changes"
        private const val AGENT_RUNS = "/api/v1/agent-runs"
        private const val START_RUN = "start_run"
        private const val RECORD_DECISION = "record_decision"
        private const val FINISH_RUN = "finish_run"
        private const val MCP_HOST = "mcp"
        const val RUN_HEADER = "X-Sdlc-Run-Id"
        private const val TRAILER_HINT =
            "Put the trailer on its own line at the end of the commit message or pull request body this decision leads to, " +
                "or decisionRef in the deployment report, so what came of it is linked to it."

        /** The ledger's tools (#78), which any agent may call. */
        val RUN_TOOLS = setOf(START_RUN, RECORD_DECISION, FINISH_RUN)
        private const val CURSOR_EXPIRED = "cursor_expired"
        private val TYPE = Regex("^[A-Z][A-Za-z0-9]*$")

        private fun blank(value: Any?): Boolean = value == null || (value is String && value.isBlank())

        private fun text(value: Any?): String? =
            when (value) {
                null -> null
                is Collection<*> -> value.joinToString(",").takeIf { it.isNotEmpty() }
                is String -> value.takeIf { it.isNotBlank() }
                else -> value.toString()
            }

        /** The arguments named, as query parameters under their REST names. */
        private fun Map<String, Any?>.query(vararg names: Pair<String, String>): Map<String, String> =
            names.mapNotNull { (argument, parameter) -> text(this[argument])?.let { parameter to it } }.toMap()

        /** The arguments named, as a JSON body. */
        private fun Map<String, Any?>.body(vararg names: String): Map<String, Any?> =
            names.filter { this[it] != null }.associateWith { this[it] }

        private fun get(
            path: String,
            vararg names: Pair<String, String>,
        ): (Map<String, Any?>) -> ApiCall = { ApiCall("GET", path, it.query(*names)) }

        private val READS: Map<String, Read> =
            mapOf(
                DESCRIBE to Read(emptyList()) { null },
                "find_node" to Read(listOf("query"), get("/api/v1/search", "query" to "q", "type" to "type", "limit" to "limit")),
                "resolve_node" to Read(listOf("identifier"), get("/api/v1/resolve", "identifier" to "identifier")),
                "get_node" to
                    Read(listOf("type", "key")) { arguments ->
                        text(arguments["type"])?.takeIf(TYPE::matches)?.let { type ->
                            ApiCall("GET", "/api/v1/nodes/$type/by-key", arguments.query("key" to "key", "asOf" to "asOf"))
                        }
                    },
                "list_edges" to
                    Read(
                        listOf("nodeId"),
                        get("/api/v1/edges", "nodeId" to "nodeId", "direction" to "direction", "edgeType" to "edgeType"),
                    ),
                "traverse" to
                    Read(
                        listOf("startId"),
                        get(
                            "/api/v1/graph/neighbourhood",
                            "startId" to "nodeId",
                            "depth" to "depth",
                            "edgeTypes" to "edgeTypes",
                            "nodeTypes" to "nodeTypes",
                            "direction" to "direction",
                        ),
                    ),
                "blast_radius" to
                    Read(
                        listOf("nodeId"),
                        get(
                            "/api/v1/graph/impact",
                            "nodeId" to "nodeId",
                            "depth" to "depth",
                            "minConfidence" to "minConfidence",
                            "direction" to "direction",
                        ),
                    ),
                "who_owns" to Read(listOf("nodeId"), get("/api/v1/graph/owners", "nodeId" to "nodeId")),
                "why_deploy_failed" to Read(listOf("deploymentId"), get("/api/v1/graph/why-failed", "deploymentId" to "deploymentId")),
                CONTEXT_PACK to
                    Read(emptyList()) {
                        val body =
                            PACK_FIELDS
                                .filter { name -> it[name] != null }
                                .associateWithTo(linkedMapOf<String, Any?>()) { name -> it[name] }
                        body["format"] = text(it["format"]) ?: "markdown"
                        body.putIfAbsent("budget", mapOf("maxTokens" to DEFAULT_PACK_TOKENS))
                        ApiCall("POST", "/api/v1/context-pack", body = body)
                    },
                "evaluate_policy" to
                    Read(listOf("action")) { ApiCall("POST", "/api/v1/policy/evaluate", body = it.body("action", "facts")) },
                WATCH_CHANGES to
                    Read(
                        emptyList(),
                        get(
                            "/api/v1/changes",
                            "cursor" to "cursor",
                            "types" to "types",
                            "ops" to "ops",
                            "environmentTiers" to "environmentTiers",
                            "keyPrefix" to "keyPrefix",
                            "limit" to "limit",
                        ),
                    ),
            )

        /** Every read tool, which the manifest must list and nothing else may. */
        val READ_TOOLS: Set<String> = READS.keys

        private val KINDS =
            mapOf(
                400 to INVALID,
                401 to "unauthenticated",
                403 to "forbidden",
                404 to "not_found",
                409 to "conflict",
                429 to "rate_limited",
                503 to "unavailable",
            )

        /** The refusal's kind for an API status, as an agent reads it before the API's words. */
        fun kindOf(status: Int): String = KINDS[status] ?: "error"
    }
}
