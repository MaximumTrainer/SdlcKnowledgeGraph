package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.graphql.agent.AgentGraphQlController
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQueries
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQuery
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** One persisted query as an agent discovers it. */
data class PersistedQueryResponse(
    val id: String,
    val name: String,
    val description: String,
    val variables: List<PersistedQuery.Variable>,
    val document: String,
)

/** The persisted queries, and where to send them. */
data class PersistedQueryListResponse(
    val endpoint: String,
    val items: List<PersistedQueryResponse>,
)

/**
 * `GET /api/v1/agent/queries` (#31 FR9): every persisted query an agent may run on
 * `POST /graphql/agent`, with the id to send, what it answers and the variables it takes.
 */
@RestController
@Tag(name = "Agents", description = "The agent query API and the MCP server's discovery")
class AgentQueriesController(
    private val queries: PersistedQueries,
) {
    @GetMapping("/api/v1/agent/queries")
    @Operation(
        summary = "List the persisted GraphQL queries an agent may run, with their ids and variables",
        description =
            "POST one to /graphql/agent as {\"id\": \"<id or name>\", \"variables\": {...}}, or in the Apollo APQ form " +
                "{\"extensions\": {\"persistedQuery\": {\"version\": 1, \"sha256Hash\": \"<id>\"}}}.",
    )
    fun list(): PersistedQueryListResponse =
        PersistedQueryListResponse(
            endpoint = AgentGraphQlController.PATH,
            items = queries.all().map { PersistedQueryResponse(it.id, it.name, it.description, it.variables, it.document) },
        )
}
