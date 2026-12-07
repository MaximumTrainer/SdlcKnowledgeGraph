import com.fasterxml.jackson.core.util.DefaultIndenter
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter
import com.fasterxml.jackson.core.util.Separators
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature

/**
 * The MCP tools an agent sees (#97 FR-1, FR-2, docs/adr/0021), generated from the registry and
 * committed as `src/main/resources/mcp/tools.json`, so a new type, property, enum value, edge or
 * template reaches every agent the moment the ontology changes, and nobody writes a tool by hand.
 *
 * The read tools come first, in a fixed order: each stands for one REST read, and takes the
 * registry's node types, edge types and templates as the enums of its arguments. Then one
 * `upsert_<Type>` for every type a person may write: its `props` are the type's properties, with
 * their types, enums, examples and required flags. A meta type is the application's own record
 * and has no tool.
 */
object McpToolManifest {
    private val MAPPER: ObjectMapper =
        ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).setDefaultPrettyPrinter(
            DefaultPrettyPrinter()
                .withSeparators(Separators.createDefaultInstance().withObjectFieldValueSpacing(Separators.Spacing.AFTER))
                .withObjectIndenter(DefaultIndenter("  ", "\n"))
                .withArrayIndenter(DefaultIndenter("  ", "\n")),
        )

    private val DIRECTIONS = listOf("out", "in", "both")

    /** The registry's formats JSON Schema checks the same way; the rest (a url in any git form) the API alone. */
    private val FORMATS = mapOf("instant" to "date-time", "email" to "email")

    fun json(ontology: GenOntology): String = MAPPER.writeValueAsString(manifest(ontology)) + "\n"

    private fun manifest(ontology: GenOntology): Map<String, Any?> =
        linkedMapOf(
            "ontologyVersion" to ontology.version,
            "tools" to readTools(ontology) + proposeTool(ontology) + runTools() + ontology.nodeTypes.filterNot { it.meta }.map { upsertTool(it, ontology) },
        )

    private fun readTools(ontology: GenOntology): List<Map<String, Any?>> {
        val types = ontology.nodeTypes.map { it.name }
        val edges = ontology.edgeTypes.map { it.name }
        val templates = ontology.templates.map { it.name }
        val nodeId = string("A node's id, Type:key, as every answer writes it (e.g. Repository:github.com/acme/payments)")
        return listOf(
            read(
                "describe_ontology",
                "Describe the ontology",
                "The ontology this graph is typed by: every node type with its properties, every edge type with the types it " +
                    "joins, the sources and templates, and the persisted queries an agent may run. Call it first.",
                emptyMap(),
            ),
            read(
                "find_node",
                "Find nodes by name",
                "Search the graph for nodes whose name or key holds the text, case-insensitive, nearest match first. Use it " +
                    "when you know roughly what a thing is called but not its id.",
                linkedMapOf(
                    "query" to string("Part of the node's name or key"),
                    "type" to enumOf(types, "Only nodes of this type"),
                    "limit" to integer("How many to answer, 1 to 50 (default 20)", 1, 50),
                ),
                listOf("query"),
            ),
            read(
                "resolve_node",
                "Resolve an identifier to a node",
                "Resolve an identifier in any form a system writes it to the one node it names: a node id (Type:key), a git " +
                    "remote (git@github.com:org/repo.git, https://...), a cloud ARN, a ServiceNow sys_id or number, or a bare key.",
                linkedMapOf("identifier" to string("The identifier, as you were given it")),
                listOf("identifier"),
            ),
            read(
                "get_node",
                "Get a node",
                "One node by its type and key: its properties, its provenance (source, when observed, confidence) and its " +
                    "freshness. With asOf, the node as the graph held it then.",
                linkedMapOf(
                    "type" to enumOf(types, "The node's type"),
                    "key" to string("The node's key: the part of its id after the first ':'"),
                    "asOf" to dateTime("An instant in the past to read the node as of (ISO-8601)"),
                ),
                listOf("type", "key"),
            ),
            read(
                "list_edges",
                "List a node's edges",
                "The edges into, out of or on both sides of a node, each with the node at its other end and its provenance.",
                linkedMapOf(
                    "nodeId" to nodeId,
                    "direction" to enumOf(DIRECTIONS, "Which edges: out of the node, into it, or both (default both)"),
                    "edgeType" to enumOf(edges, "Only edges of this type"),
                ),
                listOf("nodeId"),
            ),
            read(
                "traverse",
                "Traverse the graph",
                "The neighbourhood of a node: every node and edge within depth hops, optionally only along the edge types and " +
                    "to the node types named.",
                linkedMapOf(
                    "startId" to nodeId,
                    "depth" to integer("How many hops, 1 to 3 (default 1)", 1, 3),
                    "edgeTypes" to arrayOf(enumOf(edges, null), "Only along these edge types"),
                    "nodeTypes" to arrayOf(enumOf(types, null), "Only to these node types"),
                    "direction" to enumOf(DIRECTIONS, "Which way to walk (default both)"),
                ),
                listOf("startId"),
            ),
            read(
                "blast_radius",
                "Blast radius of a change",
                "Every node a change to this one reaches, with the path, distance and confidence that explain each, along the " +
                    "edges the ontology says propagate impact.",
                linkedMapOf(
                    "nodeId" to nodeId,
                    "depth" to integer("How many hops, 1 to 5 (default 3)", 1, 5),
                    "minConfidence" to number("The least confidence a path may have, 0 to 1 (default 0.5)", 0, 1),
                    "direction" to enumOf(listOf("downstream", "upstream"), "downstream (default): what it affects; upstream: what affects it"),
                ),
                listOf("nodeId"),
            ),
            read(
                "who_owns",
                "Who owns a node",
                "The teams that own a node, directly or through what it belongs to, with the path that says so and its confidence.",
                linkedMapOf("nodeId" to nodeId),
                listOf("nodeId"),
            ),
            read(
                "why_deploy_failed",
                "Why a deployment failed",
                "Why a deployment failed: its lineage from commit to environment, the last success before it, and the " +
                    "dependencies deployed in between.",
                linkedMapOf("deploymentId" to string("The deployment's id, Deployment:key")),
                listOf("deploymentId"),
            ),
            read(
                "context_pack",
                "Build a context pack",
                "The nodes around one or more anchors (or a template's walk from startId), ranked by relevance, cut to a budget " +
                    "of tokens, bytes or nodes and written as compact Markdown for a prompt (or jsonld, or json), every node " +
                    "cited [n1], [n2]... and every edge [e1], [e2]... Answers the pack, then its manifest as JSON: what was " +
                    "left out and why, and what each citation id stands for. Quote the ids when you rely on a fact.",
                linkedMapOf(
                    "anchors" to
                        linkedMapOf(
                            "type" to "array",
                            "items" to string("A node id, or any identifier resolve_node reads"),
                            "minItems" to 1,
                            "maxItems" to 10,
                            "description" to "The nodes to pack around, 1 to 10; or give startId and template instead",
                        ),
                    "startId" to nodeId,
                    "template" to enumOf(templates, "The template whose walk from startId shapes the pack, instead of anchors"),
                    "depth" to integer("Hops from each anchor (default 2)", 1, 3),
                    "direction" to enumOf(DIRECTIONS, "Which way to walk from each anchor (default both)"),
                    "edgeTypes" to arrayOf(enumOf(edges, null), "Only walk these edge types"),
                    "nodeTypes" to arrayOf(enumOf(types, null), "Only reach these node types"),
                    "minConfidence" to number("Leave out a node whose best path is less sure (default 0.5 for anchors)", 0, 1),
                    "budget" to
                        linkedMapOf(
                            "type" to "object",
                            "properties" to
                                linkedMapOf(
                                    "maxTokens" to integer("Estimated tokens of the pack as written", 1, 8000),
                                    "maxBytes" to integer("UTF-8 bytes of the pack as written", 1, 65536),
                                    "maxNodes" to integer("Nodes beside the anchors", 1, 500),
                                ),
                            "additionalProperties" to false,
                            "description" to "How much the pack may hold, at least one of these (default maxTokens 2000)",
                        ),
                    "format" to enumOf(listOf("markdown", "jsonld", "json"), "How the pack is written (default markdown)"),
                    "include" to
                        linkedMapOf(
                            "type" to "object",
                            "properties" to
                                linkedMapOf(
                                    "provenance" to boolean("Each fact's source and confidence in one line (default true)"),
                                    "properties" to enumOf(listOf("identity", "summary", "all"), "Which properties (default summary)"),
                                    "retired" to boolean("Facts that have ended, marked so (default false)"),
                                    "stubs" to boolean("An edge to each node the budget left out, naming it (default false)"),
                                ),
                            "additionalProperties" to false,
                            "description" to "What each node carries",
                        ),
                    "includeImpact" to boolean("Also take in what a change to each anchor reaches (not with asOf)"),
                    "asOf" to dateTime("An instant in the past to build the pack as of (ISO-8601)"),
                ),
            ),
            read(
                "evaluate_policy",
                "May an agent take an action",
                "Ask the agent-actions policy whether an action (such as rollback) may be taken on the facts it rests on, and why.",
                linkedMapOf(
                    "action" to string("The action, such as rollback"),
                    "facts" to arrayOf(string("A node id"), "The ids of the facts the action rests on"),
                ),
                listOf("action"),
            ),
            read(
                "watch_changes",
                "Watch the graph's changes",
                "A page of the graph's change log (#76): each change after the cursor, in order - what changed and how, the " +
                    "names of the properties that changed (never their values) and who changed it - and the cursor to ask " +
                    "from next. Keep the cursor and call again to follow the graph; with no cursor, the latest changes. A " +
                    "cursor older than the log is an error naming where to resync from.",
                linkedMapOf(
                    "cursor" to linkedMapOf("type" to "integer", "minimum" to 0, "description" to "The sequence to read after; the last page's nextCursor"),
                    "types" to arrayOf(enumOf(types, null), "Only changes to these node types, and to edges touching them"),
                    "ops" to
                        arrayOf(
                            enumOf(CHANGE_OPS + CHANGE_OPS.map { it.substringBefore('.') + ".*" }.distinct(), null),
                            "Only these kinds of change, or families of them as family.* - work_item.live, work_item.regressed, " +
                                "deployment.failed and deployment.lineage_unknown are derived when a deployment ends (#89)",
                        ),
                    "environmentTiers" to
                        arrayOf(
                            enumOf(ENVIRONMENT_TIERS, null),
                            "Only derived lifecycle events of deployments to environments of these tiers",
                        ),
                    "keyPrefix" to string("Only changes to a node, or an edge end, whose key starts with this"),
                    "limit" to integer("How many changes to answer, 1 to 1000 (default 100)", 1, 1000),
                ),
            ),
        )
    }

    /**
     * `propose_fact` (#74, ADR-0025): a node or relationship put in front of a curator rather than
     * written, with how sure the agent is, why, and on what evidence. Its `type` is any type a person
     * may write and any relationship between them; a proposal of the graph's own records is refused.
     * Offered only to a caller holding agent-curator.
     */
    private fun proposeTool(ontology: GenOntology): Map<String, Any?> {
        val meta = ontology.nodeTypes.filter { it.meta }.map { it.name }.toSet()
        val types =
            ontology.nodeTypes.filterNot { it.meta }.map { it.name } +
                ontology.edgeTypes.filter { edge -> (edge.from + edge.to).none { it in meta } }.map { it.name }
        val payload =
            objectSchema(
                linkedMapOf(
                    "type" to enumOf(types, "The node type, or the relationship type, proposed"),
                    "props" to linkedMapOf("type" to "object", "description" to "Its properties, as upsert_<Type> or the edge API takes them"),
                    "fromId" to string("A relationship's from end, Type:key (e.g. Repository:github.com/acme/payments)"),
                    "toId" to string("A relationship's to end, Type:key"),
                ),
                listOf("type"),
            )
        return linkedMapOf(
            "name" to "propose_fact",
            "title" to "Propose a fact for review",
            "description" to
                "Propose a node or relationship you found, for a person to accept or reject, rather than writing it. Say how " +
                "sure you are (below 1), why, and where you found it. A proposal of a fact already proposed, or one a curator " +
                "rejected, is a duplicate: stop, or with force and new evidence reopen a rejection. Needs the agent-curator role.",
            "requiresRole" to "agent-curator",
            "inputSchema" to
                objectSchema(
                    linkedMapOf(
                        "kind" to enumOf(listOf("node", "edge"), "Whether it is a node or a relationship"),
                        "payload" to payload,
                        "confidence" to linkedMapOf("type" to "number", "minimum" to 0, "maximum" to 0.99, "description" to "How sure you are"),
                        "rationale" to string("Why you believe it, in a sentence or two"),
                        "evidence" to arrayOf(string("A file and line, or a link"), "Where you found it, for the curator to check"),
                        "force" to boolean("Propose again a fact a curator rejected, on evidence the rejection did not weigh"),
                    ),
                    listOf("kind", "payload", "confidence"),
                ),
            "annotations" to linkedMapOf("readOnlyHint" to false, "destructiveHint" to false, "idempotentHint" to false, "openWorldHint" to false),
        )
    }

    /**
     * The decision ledger's tools (#78, ADR-0026): a run started, the decisions made in it with the
     * facts they cite, and its finish. Any agent may call them; they record what it did, never a fact.
     */
    private fun runTools(): List<Map<String, Any?>> {
        val runId = string("The run, as start_run answered it; the run your host set with X-Sdlc-Run-Id when omitted")
        val cite =
            objectSchema(
                linkedMapOf(
                    "nodeId" to string("A node you relied on, Type:key"),
                    "query" to string("The tool or query that answered it, such as blast_radius"),
                ),
                listOf("nodeId"),
            )
        val cites =
            linkedMapOf(
                "description" to "The facts you relied on, or \"auto\" for every node your read tools answered inside the run",
                "oneOf" to listOf(enumOf(listOf("auto"), null), arrayOf(cite, "The facts, each with the query that found it")),
            )
        val edge =
            objectSchema(
                linkedMapOf(
                    "type" to string("The relationship's type, such as DEPENDS_ON"),
                    "fromId" to string("Its from end, Type:key"),
                    "toId" to string("Its to end, Type:key"),
                ),
                listOf("type", "fromId", "toId"),
            )
        val risk =
            objectSchema(
                linkedMapOf(
                    "blastRadiusNodes" to linkedMapOf("type" to "integer", "minimum" to 0, "description" to "How many nodes the change reaches"),
                    "maxConfidence" to number("The highest confidence among the facts weighed", 0, 1),
                    "minConfidence" to number("The lowest", 0, 1),
                    "truncated" to boolean("Whether the answer weighed was cut short"),
                ),
                emptyList(),
            )
        val writes = linkedMapOf("readOnlyHint" to false, "destructiveHint" to false, "idempotentHint" to false, "openWorldHint" to false)
        return listOf(
            linkedMapOf(
                "name" to "start_run",
                "title" to "Start a run",
                "description" to
                    "Start a run before you act: the decisions you record go in it. Answers the runId; pass it to record_decision " +
                    "and finish_run, or have your host send it as X-Sdlc-Run-Id so what your read tools answer is recorded as consulted.",
                "inputSchema" to
                    objectSchema(
                        linkedMapOf(
                            "goal" to bounded("What the run is for, in a sentence", MAX_GOAL),
                            "host" to string("Where you run, such as github-actions; mcp when omitted"),
                            "externalRef" to string("A link to the run where it ran, such as a workflow run's URL"),
                        ),
                        listOf("goal"),
                    ),
                "annotations" to writes,
            ),
            linkedMapOf(
                "name" to "record_decision",
                "title" to "Record a decision",
                "description" to
                    "Record what you did or deliberately did not do, on which node, why, and the facts you relied on. Answers the " +
                    "trailer to paste on its own line in the commit message or pull request body it leads to, so what came of it " +
                    "is linked back. The ledger keeps the rationale you give; never put prompts or secrets in it.",
                "inputSchema" to
                    objectSchema(
                        linkedMapOf(
                            "runId" to runId,
                            "kind" to enumOf(listOf("act", "abstain", "propose", "escalate"), "Acted, declined, proposed a fact, or handed to a person"),
                            "action" to bounded("What, such as open-pr or promote", MAX_ACTION),
                            "target" to string("The node acted on, Type:key"),
                            "rationale" to bounded("Why, in a sentence or two", MAX_RATIONALE),
                            "cites" to cites,
                            "citedEdges" to arrayOf(edge, "Relationships you relied on"),
                            "riskAssessment" to risk,
                        ),
                        listOf("kind", "action", "target", "rationale"),
                    ),
                "annotations" to writes,
            ),
            linkedMapOf(
                "name" to "finish_run",
                "title" to "Finish a run",
                "description" to "Finish the run, once. A run left open is marked abandoned after the run timeout.",
                "inputSchema" to
                    objectSchema(
                        linkedMapOf("runId" to runId, "status" to enumOf(listOf("succeeded", "failed", "abandoned"), "How it ended")),
                        listOf("status"),
                    ),
                "annotations" to writes,
            ),
        )
    }

    private fun bounded(
        description: String,
        maxLength: Int,
    ) = linkedMapOf("type" to "string", "maxLength" to maxLength, "description" to description)

    private const val MAX_GOAL = 1000
    private const val MAX_ACTION = 200
    private const val MAX_RATIONALE = 2000

    private fun upsertTool(
        type: GenNodeType,
        ontology: GenOntology,
    ): Map<String, Any?> {
        val props =
            linkedMapOf(
                "type" to "object",
                "description" to "The ${type.name}'s properties. Its key is made from ${type.identity.joinToString()}.",
                "properties" to type.properties.associateTo(linkedMapOf()) { it.name to propertySchema(it) },
                "required" to type.properties.filter { it.required }.map { it.name },
                "additionalProperties" to false,
            )
        val properties = linkedMapOf<String, Any?>("props" to props)
        if (ontology.sources.isNotEmpty()) {
            properties["sourceSystem"] =
                enumOf(ontology.sources.map { it.name }, "The source the fact is stated as (default manual); the policy decides who may")
        }
        return linkedMapOf(
            "name" to "upsert_${type.name}",
            "title" to "Create or update a ${type.name}",
            "description" to
                listOfNotNull(
                    type.description?.trim(),
                    "Creates the ${type.name}, or replaces the properties of the one with the same key. Needs graph:write and a " +
                        "role that may create or update it.",
                ).joinToString(" "),
            "nodeType" to type.name,
            "inputSchema" to objectSchema(properties, listOf("props")),
            "annotations" to linkedMapOf("readOnlyHint" to false, "destructiveHint" to false, "idempotentHint" to true, "openWorldHint" to false),
        )
    }

    private fun propertySchema(property: GenProperty): Map<String, Any?> {
        val schema = linkedMapOf<String, Any?>()
        when (property.type) {
            "int" -> schema["type"] = "integer"
            "float" -> schema["type"] = "number"
            "boolean" -> schema["type"] = "boolean"
            "string[]" -> {
                schema["type"] = "array"
                schema["items"] = mapOf("type" to "string")
            }
            "instant" -> {
                schema["type"] = "string"
                schema["format"] = "date-time"
            }
            else -> schema["type"] = "string"
        }
        FORMATS[property.format]?.let { if (schema["type"] == "string") schema["format"] = it }
        property.description?.let { schema["description"] = it }
        property.enum?.takeIf { it.isNotEmpty() }?.let { schema["enum"] = it }
        property.examples.takeIf { it.isNotEmpty() }?.let { schema["examples"] = it }
        property.deprecated?.let {
            schema["deprecated"] = true
            schema["description"] =
                listOfNotNull(
                    property.description,
                    "Deprecated since ${it.since}" + (it.replacedBy?.let { by -> "; use $by" } ?: "") + ".",
                ).joinToString(" ")
        }
        return schema
    }

    private fun read(
        name: String,
        title: String,
        description: String,
        properties: Map<String, Any?>,
        required: List<String> = emptyList(),
    ): Map<String, Any?> =
        linkedMapOf(
            "name" to name,
            "title" to title,
            "description" to description,
            "inputSchema" to objectSchema(properties, required),
            "annotations" to linkedMapOf("readOnlyHint" to true, "destructiveHint" to false, "idempotentHint" to true, "openWorldHint" to false),
        )

    private fun objectSchema(
        properties: Map<String, Any?>,
        required: List<String>,
    ): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "object", "properties" to properties).apply {
            if (required.isNotEmpty()) put("required", required)
            put("additionalProperties", false)
        }

    private fun string(description: String) = linkedMapOf("type" to "string", "description" to description)

    private fun boolean(description: String) = linkedMapOf("type" to "boolean", "description" to description)

    private fun dateTime(description: String) = linkedMapOf("type" to "string", "format" to "date-time", "description" to description)

    private fun integer(
        description: String,
        minimum: Int,
        maximum: Int,
    ) = linkedMapOf("type" to "integer", "minimum" to minimum, "maximum" to maximum, "description" to description)

    private fun number(
        description: String,
        minimum: Int,
        maximum: Int,
    ) = linkedMapOf("type" to "number", "minimum" to minimum, "maximum" to maximum, "description" to description)

    /** The feed's kinds of change, as the backend's ChangeOp names them; a backend test fails if they drift. */
    private val CHANGE_OPS =
        listOf(
            "node.created",
            "node.updated",
            "node.retired",
            "node.restored",
            "node.deleted",
            "edge.created",
            "edge.updated",
            "edge.deleted",
            "proposal.accepted",
            "proposal.rejected",
            "work_item.live",
            "work_item.regressed",
            "deployment.failed",
            "deployment.lineage_unknown",
        )

    /** The environment tiers (#87), most critical first; a backend test fails if they drift. */
    private val ENVIRONMENT_TIERS = listOf("production", "pre_production", "development", "other")

    private fun enumOf(
        values: List<String>,
        description: String?,
    ): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "string", "enum" to values).apply { description?.let { put("description", it) } }

    private fun arrayOf(
        items: Map<String, Any?>,
        description: String,
    ) = linkedMapOf("type" to "array", "items" to items, "description" to description)
}
