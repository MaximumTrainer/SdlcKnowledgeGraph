package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.dig
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.http.HttpMethod

/**
 * The agent query API (#31): persisted GraphQL queries at /graphql/agent, listed at
 * /api/v1/agent/queries, asked as the agent or user a step names.
 */
class AgentQuerySteps(
    private val world: ApiWorld,
    private val agents: AgentWorld,
    private val objectMapper: ObjectMapper,
) {
    @When("the agent {string} lists the persisted queries")
    fun theAgentListsThePersistedQueries(agent: String) {
        world.exchangeAs(agents.authorization(agent), HttpMethod.GET, QUERIES)
    }

    @Then("the persisted queries include {string}")
    fun thePersistedQueriesInclude(names: String) {
        val listed = world.lastBody().path("items").map { it.path("name").asText() }
        val missing = names.split(",").map(String::trim) - listed.toSet()
        assertTrue(missing.isEmpty(), "missing $missing from $listed")
    }

    @Then("the persisted query {string} takes the variable {string} of type {string}")
    fun thePersistedQueryTakesTheVariable(
        name: String,
        variable: String,
        type: String,
    ) {
        val query = world.lastBody().path("items").first { it.path("name").asText() == name }
        val declared = query.path("variables").first { it.path("name").asText() == variable }
        assertEquals(type, declared.path("type").asText())
        assertEquals(64, query.path("id").asText().length)
    }

    @When("the agent {string} posts to the agent endpoint:")
    fun theAgentPostsToTheAgentEndpoint(
        agent: String,
        body: String,
    ) {
        world.exchangeAs(agents.authorization(agent), HttpMethod.POST, AGENT_ENDPOINT, objectMapper.readTree(body))
    }

    @When("the agent {string} runs the persisted query {string} by its hash with variables:")
    fun theAgentRunsByHash(
        agent: String,
        name: String,
        variables: String,
    ) {
        val body = mapOf("id" to hashOf(name), "variables" to objectMapper.readTree(variables))
        world.exchangeAs(agents.authorization(agent), HttpMethod.POST, AGENT_ENDPOINT, body)
    }

    @When("the agent {string} runs the persisted query {string} in the APQ form with variables:")
    fun theAgentRunsInTheApqForm(
        agent: String,
        name: String,
        variables: String,
    ) {
        val body =
            mapOf(
                "variables" to objectMapper.readTree(variables),
                "extensions" to mapOf("persistedQuery" to mapOf("version" to 1, "sha256Hash" to hashOf(name))),
            )
        world.exchangeAs(agents.authorization(agent), HttpMethod.POST, AGENT_ENDPOINT, body)
    }

    @When("{string} with scopes {string} and roles {string} runs the persisted query {string}")
    fun aUserRunsThePersistedQuery(
        subject: String,
        scopes: String,
        roles: String,
        name: String,
    ) {
        val body = mapOf("id" to hashOf(name), "variables" to mapOf("nodeId" to "Repository:github.com/acme/payments"))
        world.exchangeAs(agents.user(subject, scopes, roles), HttpMethod.POST, AGENT_ENDPOINT, body)
    }

    @Then("the answer names the owner {string} via {string} at confidence {double}")
    fun theAnswerNamesTheOwner(
        team: String,
        edge: String,
        confidence: Double,
    ) {
        val owners = world.lastBody().dig("data.owners.owners")
        val owner = owners.firstOrNull { it.path("team").path("id").asText() == team } ?: error("$team not in $owners")
        assertEquals(confidence, owner.path("confidence").asDouble(), TOLERANCE)
        assertTrue(owner.path("via").any { it.path("edge").asText() == edge }, "no $edge step in ${owner.path("via")}")
        assertTrue(owner.path("team").has("provenance"), "the owner carries no provenance: $owner")
    }

    @Then("the answer's meta names the persisted query {string} and the policy revision")
    fun theMetaNamesTheQuery(name: String) {
        val meta = meta()
        assertEquals(hashOf(name), meta.path("persistedQueryId").asText())
        assertEquals(name, meta.path("persistedQueryName").asText())
        assertTrue(meta.path("policyRevision").asText().startsWith("sdlc-authz-"), meta.toString())
    }

    @Then("the answer's meta reports freshness")
    fun theMetaReportsFreshness() {
        assertTrue(meta().path("freshness").isObject, meta().toString())
    }

    @Then("the answer field {string} is {string}")
    fun theAnswerFieldIs(
        path: String,
        expected: String,
    ) {
        assertEquals(expected, world.lastBody().dig(path).asText(), world.lastResponse().body)
    }

    @Then("the answer field {string} is null")
    fun theAnswerFieldIsNull(path: String) {
        assertTrue(world.lastBody().dig(path).isNull, world.lastResponse().body)
    }

    @Then("the answer's meta says {int} node was hidden by the policy")
    fun theMetaSaysHidden(count: Int) {
        assertEquals(count, meta().path("truncatedByPolicy").asInt(), meta().toString())
    }

    private fun meta(): JsonNode = world.lastBody().dig("extensions.meta")

    /** The id a persisted query is addressed by, read from the listing as any client would. */
    private fun hashOf(name: String): String {
        val listing = objectMapper.readTree(world.peek(QUERIES).body)
        return listing
            .path("items")
            .first { it.path("name").asText() == name }
            .path("id")
            .asText()
    }

    private companion object {
        const val QUERIES = "/api/v1/agent/queries"
        const val AGENT_ENDPOINT = "/graphql/agent"
        const val TOLERANCE = 1e-9
    }
}
