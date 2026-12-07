package com.repodatagraph.adapter.`in`.security

import com.repodatagraph.domain.policy.AuthzAction
import com.repodatagraph.domain.policy.AuthzResource
import com.repodatagraph.domain.policy.ResourceKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * What a request does and to what, as the policy is asked (#30 FR5): the action follows the route's
 * scopes, and the resource is a node type wherever the path names one.
 */
class RouteAuthzTest {
    private fun actions(
        method: String,
        path: String,
        document: String? = null,
    ): Set<AuthzAction> = RouteAuthz.actions(method, path, ScopePolicy.requirementFor(method, path)!!, document)

    private fun resource(
        method: String,
        path: String,
        parameters: Map<String, String> = emptyMap(),
        document: String? = null,
    ): AuthzResource = RouteAuthz.resource(method, path, { parameters[it] }, document)

    @Test
    fun `reads are read, and reads sent as a POST are query`() {
        assertEquals(setOf(AuthzAction.READ), actions("GET", "/api/v1/nodes/Repository"))
        assertEquals(setOf(AuthzAction.QUERY), actions("POST", "/api/v1/impact"))
        assertEquals(setOf(AuthzAction.QUERY), actions("POST", "/api/v1/policy/explain"))
    }

    @Test
    fun `writes are named by what they do`() {
        assertEquals(setOf(AuthzAction.CREATE), actions("POST", "/api/v1/nodes/Repository"))
        assertEquals(setOf(AuthzAction.UPDATE), actions("PUT", "/api/v1/nodes/Repository/github.com/acme/payments"))
        assertEquals(setOf(AuthzAction.DELETE), actions("DELETE", "/api/v1/nodes/Repository/github.com/acme/payments"))
        assertEquals(setOf(AuthzAction.LINK), actions("POST", "/api/v1/edges"))
        assertEquals(setOf(AuthzAction.SYNC), actions("POST", "/api/v1/connectors/github/sync"))
        assertEquals(setOf(AuthzAction.ADMIN), actions("POST", "/api/v1/lifecycle/migrations/apply"))
    }

    @Test
    fun `submitting a proposal is propose, and deciding one is review (#74)`() {
        assertEquals(setOf(AuthzAction.PROPOSE), actions("POST", "/api/v1/proposals"))
        assertEquals(setOf(AuthzAction.REVIEW), actions("POST", "/api/v1/proposals/6f1c3a52/accept"))
        assertEquals(setOf(AuthzAction.REVIEW), actions("POST", "/api/v1/proposals/6f1c3a52/reject"))
        assertEquals(setOf(AuthzAction.READ), actions("GET", "/api/v1/proposals"))
        assertEquals(setOf(AuthzAction.READ), actions("GET", "/api/v1/proposals/6f1c3a52"))
    }

    @Test
    fun `writing to the agent ledger is record, on graph read, and reading it is read (#78)`() {
        assertEquals(setOf(AuthzAction.RECORD), actions("POST", "/api/v1/agent-runs"))
        assertEquals(setOf(AuthzAction.RECORD), actions("POST", "/api/v1/agent-runs/r-1/decisions"))
        assertEquals(setOf(AuthzAction.RECORD), actions("POST", "/api/v1/agent-runs/r-1/finish"))
        assertEquals(setOf(AuthzAction.RECORD), actions("POST", "/api/v1/agent-runs/r-1/consulted"))
        assertEquals(setOf(AuthzAction.READ), actions("GET", "/api/v1/agent-runs"))
        assertEquals(setOf(AuthzAction.READ), actions("GET", "/api/v1/agent-runs/r-1"))
        assertEquals(setOf(AuthzAction.READ), actions("GET", "/api/v1/graph/agent-activity"))
        // The ledger is about attribution, not permission: a key that may only read may record.
        assertEquals(
            RouteRequirement.Scopes(setOf(GraphScope.READ)),
            ScopePolicy.requirementFor("POST", "/api/v1/agent-runs/r-1/decisions"),
        )
    }

    @Test
    fun `a run is a node of its own type, and the ledger's reads are filtered (#78)`() {
        assertEquals(AuthzResource(ResourceKind.NODE, type = "AgentRun"), resource("POST", "/api/v1/agent-runs"))
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "AgentRun", key = "r-1"),
            resource("POST", "/api/v1/agent-runs/r-1/decisions"),
        )
        assertEquals(AuthzResource(ResourceKind.NODE, type = "AgentRun", filtered = true), resource("GET", "/api/v1/agent-runs"))
        assertEquals(AuthzResource(ResourceKind.ENDPOINT, filtered = true), resource("GET", "/api/v1/graph/agent-activity"))
    }

    @Test
    fun `a proposal is a node of its own type, its reads filtered by what each proposes (#74)`() {
        assertEquals(AuthzResource(ResourceKind.NODE, type = "Proposal", filtered = true), resource("GET", "/api/v1/proposals"))
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "Proposal", key = "6f1c3a52", filtered = true),
            resource("GET", "/api/v1/proposals/6f1c3a52"),
        )
        assertEquals(AuthzResource(ResourceKind.NODE, type = "Proposal"), resource("POST", "/api/v1/proposals"))
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "Proposal", key = "6f1c3a52"),
            resource("POST", "/api/v1/proposals/6f1c3a52/accept"),
        )
    }

    @Test
    fun `a GraphQL document is asked about each thing it does`() {
        assertEquals(setOf(AuthzAction.QUERY), actions("POST", "/graphql", "{ repositories { id } }"))
        assertEquals(
            setOf(AuthzAction.QUERY, AuthzAction.DELETE),
            actions("POST", "/graphql", "query Q { repositories { id } } mutation M { deleteRepository(id: \"x\") }"),
        )
        assertEquals(setOf(AuthzAction.QUERY, AuthzAction.UPDATE), actions("POST", "/graphql", "not graphql"))
    }

    @Test
    fun `a node route names its type, and its key wherever the path or query carries one`() {
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "Repository", key = "github.com/acme/payments", filtered = true),
            resource("GET", "/api/v1/nodes/Repository/github.com/acme/payments"),
        )
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "Repository", key = "github.com/acme/payments"),
            resource("POST", "/api/v1/nodes/Repository/github.com/acme/payments/merge"),
        )
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "Repository", key = "a/b", filtered = true),
            resource("GET", "/api/v1/nodes/Repository/by-key", mapOf("key" to "a/b")),
        )
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "ServicePrincipal", filtered = true),
            resource("GET", "/api/v1/service-principals"),
        )
    }

    @Test
    fun `only the reads the policy filters are marked filtered`() {
        assertEquals(true, resource("GET", "/api/v1/edges").filtered)
        assertEquals(true, resource("GET", "/api/v1/graph/neighbourhood").filtered)
        assertEquals(false, resource("GET", "/api/v1/repositories").filtered)
        assertEquals(false, resource("GET", "/api/v1/lifecycle/history").filtered)
        assertEquals(true, resource("GET", "/api/v1/sync-runs").filtered, "holds nothing labelled")
        assertEquals(true, resource("GET", "/api/v1/lifecycle").filtered, "holds nothing labelled")
        assertEquals(true, resource("GET", "/api/v1/freshness").filtered, "holds nothing labelled")
        // The answer-quality reports name fixture nodes, never the graph's own (#32).
        assertEquals(true, resource("GET", "/api/v1/eval/latest").filtered, "holds nothing labelled")
        assertEquals(true, resource("GET", "/api/v1/eval/runs").filtered, "holds nothing labelled")
        assertEquals(false, resource("POST", "/api/v1/impact").filtered)
        // A context pack filters its own candidates before it ranks them (#79, FR9).
        assertEquals(true, resource("POST", "/api/v1/context-pack").filtered)
        assertEquals(true, resource("POST", "/graphql", document = "{ node(id: \"Team:x\") { id } }").filtered)
        assertEquals(false, resource("POST", "/graphql", document = "{ repositories { id } }").filtered)
    }

    @Test
    fun `the agent surfaces are reads, filtered wherever what they return is`() {
        // The MCP endpoint returns nothing of the graph itself: each tool call is a request of its own,
        // decided and filtered as that request (#31, #97).
        assertEquals(setOf(AuthzAction.QUERY), actions("POST", "/mcp"))
        assertEquals(AuthzResource(ResourceKind.ENDPOINT, filtered = true), resource("POST", "/mcp"))
        // Resolving and searching answer the node API's own shapes, which the policy filters.
        assertEquals(true, resource("GET", "/api/v1/resolve").filtered)
        assertEquals(true, resource("GET", "/api/v1/search").filtered)
        assertEquals(true, resource("GET", "/api/v1/agent/queries").filtered, "holds nothing labelled")
    }

    @Test
    fun `the change feed filters each event itself, and a subscription is a node of its own type`() {
        // A page and a stream pass every event through the policy's filter (#76, FR3).
        assertEquals(AuthzResource(ResourceKind.ENDPOINT, filtered = true), resource("GET", "/api/v1/changes"))
        assertEquals(AuthzResource(ResourceKind.ENDPOINT, filtered = true), resource("GET", "/api/v1/changes/stream"))
        // A subscription is decided as its type, so the rules about who may create one can name it (FR5).
        assertEquals(setOf(AuthzAction.CREATE), actions("POST", "/api/v1/subscriptions"))
        assertEquals(AuthzResource(ResourceKind.NODE, type = "Subscription"), resource("POST", "/api/v1/subscriptions"))
        assertEquals(setOf(AuthzAction.DELETE), actions("DELETE", "/api/v1/subscriptions/abc"))
        assertEquals(
            AuthzResource(ResourceKind.NODE, type = "Subscription", key = "abc", filtered = true),
            resource("GET", "/api/v1/subscriptions/abc/deliveries"),
        )
    }

    @Test
    fun `a persisted query is decided as the document it names, and says it came through the agent API`() {
        assertEquals(setOf(AuthzAction.QUERY), actions("POST", "/graphql/agent", "query findNode { node(id: \"Team:x\") { id } }"))
        // No document: the endpoint answers with a refusal of its own and reads nothing.
        assertEquals(setOf(AuthzAction.QUERY), actions("POST", "/graphql/agent", null))
        assertEquals(true, resource("POST", "/graphql/agent", document = "query findNode { node(id: \"Team:x\") { id } }").filtered)
        assertEquals(
            false,
            resource("POST", "/graphql/agent", document = "query whoOwns { owners(nodeId: \"Team:x\") { node { id } } }").filtered,
        )
        assertEquals(true, resource("POST", "/graphql/agent", document = null).filtered)
        assertEquals(mapOf("api" to "agent"), RouteAuthz.context("/graphql/agent"))
        assertEquals(emptyMap<String, Any?>(), RouteAuthz.context("/graphql"))
    }
}
