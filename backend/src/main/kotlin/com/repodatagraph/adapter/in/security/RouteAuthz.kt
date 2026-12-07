package com.repodatagraph.adapter.`in`.security

import com.repodatagraph.domain.model.ServicePrincipal
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.policy.AuthzAction
import com.repodatagraph.domain.policy.AuthzResource
import com.repodatagraph.domain.policy.ResourceKind
import graphql.GraphQLException
import graphql.language.Field
import graphql.language.OperationDefinition
import graphql.parser.Parser

/**
 * What a request does and to what, as the policy is asked (#30 FR5, #95 FR-1): the action and the
 * resource of a route, read from the same route families [ScopePolicy] declares.
 *
 * The action follows the family's scopes, so the default policy - which asks of each action exactly
 * the scopes ScopePolicy names - answers every route as the scope check did (DefaultPolicyParityTest):
 * a read is `read`, a read sent as a POST `query`, a route that needs graph:admin `admin`, and any
 * other write `create`, `update` or `delete` by its method, `link` for a relationship and `sync` for a
 * connector run.
 *
 * The resource is a node type where the path names one, so a type above the caller's clearance is
 * refused before anything is read; and a read says whether what it returns is filtered by the policy
 * (PolicyResponseAdvice, AsOfResolver), or holds nothing labelled, or else must be refused to a caller
 * not cleared for everything.
 */
@Suppress("TooManyFunctions") // One per kind of route the policy is asked about.
object RouteAuthz {
    private const val NODES = "/api/v1/nodes/"
    private const val EDGES = "/api/v1/edges"
    private const val LINKS = "/api/v1/links/"
    private const val CONNECTORS = "/api/v1/connectors/"
    private const val POLICY = "/api/v1/policy"
    private const val NEIGHBOURHOOD = "/api/v1/graph/neighbourhood"
    private const val BY_KEY = "by-key"
    private const val SYNC_SUFFIX = "/sync"

    /** The GraphQL query fields whose nodes the policy filters (AsOfResolver). */
    val FILTERED_GRAPHQL_FIELDS = setOf("node", "edges", "__typename")

    /**
     * Reads that return no node or property the registry labels: the state of the connectors and
     * their runs, how fresh each source is, the lifecycle's settings and migrations, the answer-quality
     * reports, the ontology and the policy itself. With nothing to filter, they are answered to any reader the scopes and roles
     * allow, whatever their clearance.
     */
    private val UNLABELLED_READS =
        listOf(
            "/api/v1/connectors",
            "/api/v1/sync-runs",
            "/api/v1/freshness",
            "/api/v1/ontology",
            "/api/v1/lifecycle/migrations",
            "/api/v1/agent/queries",
            // The answer-quality harness's reports (#32): scored against fixture nodes, not the graph's own.
            "/api/v1/eval",
        )

    /** Reads that answer the node API's own shapes, which PolicyResponseAdvice filters (#97). */
    private val NODE_LOOKUPS = setOf("/api/v1/resolve", "/api/v1/search")
    private const val LIFECYCLE_STATUS = "/api/v1/lifecycle"

    /** The actions a request to a route needs decided, one per kind of thing it does. */
    fun actions(
        method: String,
        path: String,
        requirement: RouteRequirement,
        graphQlDocument: String?,
    ): Set<AuthzAction> =
        when (requirement) {
            is RouteRequirement.Scopes -> setOf(actionOf(method.uppercase(), path, requirement.scopes))
            RouteRequirement.ByGraphQlOperation -> graphQlActions(graphQlDocument)
            // A persisted query is only a query. No document is no query at all, which the endpoint
            // refuses itself, reading nothing.
            RouteRequirement.ByPersistedQuery -> if (graphQlDocument == null) setOf(AuthzAction.QUERY) else graphQlActions(graphQlDocument)
            is RouteRequirement.Public -> emptySet()
        }

    private fun actionOf(
        method: String,
        path: String,
        scopes: Set<GraphScope>,
    ): AuthzAction =
        when {
            // Recording in the agent ledger (#78, ADR-0026), on graph:read.
            method == "POST" && under(path, AGENT_RUNS) -> AuthzAction.RECORD
            GraphScope.ADMIN in scopes -> AuthzAction.ADMIN
            GraphScope.WRITE !in scopes -> if (method == "GET" || method == "HEAD") AuthzAction.READ else AuthzAction.QUERY
            else -> writeActionOf(path) ?: methodActionOf(method)
        }

    /** A write named by what it writes rather than how: a relationship, a connector run, a proposal or a decision on one. */
    private fun writeActionOf(path: String): AuthzAction? =
        when {
            // Proposing a fact, and a person's decision on one (#74, ADR-0025).
            under(path, PROPOSALS) -> if (path.endsWith(ACCEPT) || path.endsWith(REJECT)) AuthzAction.REVIEW else AuthzAction.PROPOSE
            path.startsWith(LINKS) || path == EDGES || path.startsWith("$EDGES/") -> AuthzAction.LINK
            path.startsWith(CONNECTORS) && path.endsWith(SYNC_SUFFIX) -> AuthzAction.SYNC
            else -> null
        }

    private fun methodActionOf(method: String): AuthzAction =
        when (method) {
            "DELETE" -> AuthzAction.DELETE
            "PUT", "PATCH" -> AuthzAction.UPDATE
            else -> AuthzAction.CREATE
        }

    /**
     * A query is `query`; each mutation field is the action it performs. A document that cannot be
     * read is treated as both a query and a write, as [GraphQlScopes] treats it.
     */
    private fun graphQlActions(document: String?): Set<AuthzAction> {
        val required = GraphQlScopes.required(document)
        val operations = document?.let(::operations)
        val actions = mutableSetOf<AuthzAction>()
        if (GraphScope.READ in required) actions += AuthzAction.QUERY
        if (GraphScope.WRITE in required) {
            val mutations = operations?.filter { it.operation == OperationDefinition.Operation.MUTATION }
            val fields = mutations?.flatMap { topLevelFields(it) }.orEmpty()
            actions += if (fields.isEmpty()) setOf(AuthzAction.UPDATE) else fields.map(::mutationAction)
        }
        return actions
    }

    private fun mutationAction(field: String): AuthzAction =
        when {
            field.startsWith("delete") -> AuthzAction.DELETE
            field.startsWith("register") || field.startsWith("create") -> AuthzAction.CREATE
            field.startsWith("link") || field.startsWith("add") -> AuthzAction.LINK
            else -> AuthzAction.UPDATE
        }

    /** What a request to [path] acts on. [parameter] reads a query parameter, for a key sent as one. */
    fun resource(
        method: String,
        path: String,
        parameter: (String) -> String?,
        graphQlDocument: String? = null,
    ): AuthzResource {
        val read = method.uppercase() in setOf("GET", "HEAD")
        val managed = managedResource(path, read)
        return when {
            path.startsWith(NODES) -> nodeResource(path.removePrefix(NODES), read, parameter)
            managed != null -> managed
            path == EDGES -> if (read) AuthzResource(ResourceKind.ENDPOINT, filtered = true) else AuthzResource(ResourceKind.EDGE)
            // Each tool call on /mcp is a request of its own, decided and filtered as that request (ADR-0021).
            path in FILTERED_ENDPOINTS -> AuthzResource(ResourceKind.ENDPOINT, filtered = true)
            under(path, POLICY) -> AuthzResource(ResourceKind.POLICY, filtered = true)
            path == GRAPHQL || path == AGENT_GRAPHQL -> graphQlResource(path, graphQlDocument)
            read && (path in NODE_LOOKUPS || unlabelled(path)) -> AuthzResource(ResourceKind.ENDPOINT, filtered = true)
            else -> AuthzResource(ResourceKind.ENDPOINT, filtered = false)
        }
    }

    /**
     * A GraphQL request, filtered when every field its document reads is. A request to the agent query
     * API that names no persisted query is refused by the endpoint itself, reading nothing (#31).
     */
    private fun graphQlResource(
        path: String,
        document: String?,
    ): AuthzResource =
        AuthzResource(ResourceKind.ENDPOINT, filtered = (path == AGENT_GRAPHQL && document == null) || graphQlFiltered(document))

    /**
     * What the policy is told of where the request came in, beyond the mode and method: a request to
     * the agent query API says so (`api: agent`), which the `agents.api` rule reads (#31).
     */
    fun context(path: String): Map<String, Any?> = if (path == AGENT_GRAPHQL) mapOf("api" to "agent") else emptyMap()

    /** Whether [path] is [root] or anything under it. */
    private fun under(
        path: String,
        root: String,
    ): Boolean = path == root || path.startsWith("$root/")

    private fun nodeResource(
        rest: String,
        read: Boolean,
        parameter: (String) -> String?,
    ): AuthzResource {
        val type = rest.substringBefore('/')
        val remainder = rest.substringAfter('/', "")
        val key =
            when {
                remainder == BY_KEY || remainder.startsWith("$BY_KEY/") -> parameter("key")
                remainder.isEmpty() -> null
                else -> remainder.removeSuffix("/merge")
            }
        return AuthzResource(ResourceKind.NODE, type = type.ifBlank { null }, key = key?.ifBlank { null }, filtered = read)
    }

    /** A meta type with an API of its own, decided as that type so the rules can name it. */
    private fun managedResource(
        path: String,
        read: Boolean,
    ): AuthzResource? =
        when {
            under(path, ServicePrincipal.API_PATH) ->
                AuthzResource(ResourceKind.NODE, type = ServicePrincipal.NODE_TYPE, filtered = true)
            // Answered only to its owner or an administrator (#76, FR5).
            under(path, SUBSCRIPTIONS) -> subscriptionResource(path, read)
            // The queue is filtered by the types each proposal names (#74).
            under(path, PROPOSALS) -> proposalResource(path, read)
            // A run, decided as its type; its reads are filtered by what its decisions cite (#78).
            under(path, AGENT_RUNS) -> keyedResource(path, AGENT_RUNS, AGENT_RUN, read)
            else -> null
        }

    private fun subscriptionResource(
        path: String,
        read: Boolean,
    ): AuthzResource {
        val id = path.removePrefix(SUBSCRIPTIONS).removePrefix("/").substringBefore('/')
        return AuthzResource(ResourceKind.NODE, type = Subscription.NODE_TYPE, key = id.ifBlank { null }, filtered = read)
    }

    private fun proposalResource(
        path: String,
        read: Boolean,
    ): AuthzResource = keyedResource(path, PROPOSALS, PROPOSAL, read)

    private fun keyedResource(
        path: String,
        root: String,
        type: String,
        read: Boolean,
    ): AuthzResource {
        val id = path.removePrefix(root).removePrefix("/").substringBefore('/')
        return AuthzResource(ResourceKind.NODE, type = type, key = id.ifBlank { null }, filtered = read)
    }

    private fun unlabelled(path: String): Boolean =
        path == LIFECYCLE_STATUS || UNLABELLED_READS.any { path == it || path.startsWith("$it/") }

    /** Whether every query field the document reads is one whose nodes the policy filters. */
    private fun graphQlFiltered(document: String?): Boolean {
        val operations = document?.let(::operations) ?: return false
        return operations
            .filter { it.operation != OperationDefinition.Operation.MUTATION }
            .flatMap { topLevelFields(it) }
            .all { it in FILTERED_GRAPHQL_FIELDS }
    }

    private fun operations(document: String): List<OperationDefinition>? =
        try {
            Parser.parse(document).getDefinitionsOfType(OperationDefinition::class.java)
        } catch (_: GraphQLException) {
            null
        }

    /** The fields an operation selects at its root; a fragment spread there counts as unknown. */
    private fun topLevelFields(operation: OperationDefinition): List<String> =
        operation.selectionSet.selections.map { (it as? Field)?.name ?: "..." }

    private const val GRAPHQL = "/graphql"
    private const val AGENT_GRAPHQL = "/graphql/agent"
    private const val MCP = "/mcp"
    private const val CONTEXT_PACK = "/api/v1/context-pack"
    private const val SUBSCRIPTIONS = "/api/v1/subscriptions"
    private const val PROPOSALS = "/api/v1/proposals"
    private const val PROPOSAL = "Proposal"
    private const val ACCEPT = "/accept"
    private const val AGENT_RUNS = "/api/v1/agent-runs"
    private const val AGENT_RUN = "AgentRun"
    private const val AGENT_ACTIVITY = "/api/v1/graph/agent-activity"
    private const val REJECT = "/reject"

    /** A page or a stream of the change feed passes every event through the policy's filter (#76, FR3). */
    private const val CHANGES = "/api/v1/changes"
    private const val CHANGE_STREAM = "/api/v1/changes/stream"
    private val FILTERED_ENDPOINTS = setOf(NEIGHBOURHOOD, MCP, CONTEXT_PACK, CHANGES, CHANGE_STREAM, AGENT_ACTIVITY)
}
