package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.McpWorld
import com.repodatagraph.acceptance.support.dig
import com.repodatagraph.domain.ontology.OntologyRegistry
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.web.client.RestTemplate

/**
 * Agents through MCP (#31, #97): the tool list read against the registry the application loaded, and
 * tool calls made as the caller a step names, asserted on the `{result, citations}` each answers.
 */
class McpSteps(
    private val mcp: McpWorld,
    private val agents: AgentWorld,
    private val world: ApiWorld,
    private val registry: OntologyRegistry,
    private val objectMapper: ObjectMapper,
) {
    private var refusal: Pair<Int, JsonNode>? = null

    @When("an MCP client lists the tools")
    fun anMcpClientListsTheTools() {
        mcp.listTools()
    }

    @Then("the tools include {string}")
    fun theToolsInclude(names: String) {
        val missing = names.split(",").map(String::trim) - mcp.names().toSet()
        assertTrue(missing.isEmpty(), "missing $missing from ${mcp.names()}")
    }

    @Then("there is an upsert tool for every node type the registry lets a person write, and none for its meta types")
    fun thereIsAnUpsertToolPerWritableType() {
        val expected =
            registry
                .allNodeTypes()
                .filterNot { it.meta }
                .map { "upsert_${it.name}" }
                .sorted()
        val actual = mcp.names().filter { it.startsWith(UPSERT) }.sorted()
        assertEquals(expected, actual)
    }

    @Then("the tool {string} lists every property of {string} in the registry, with its required flags")
    fun theToolListsEveryProperty(
        tool: String,
        type: String,
    ) {
        val nodeType = checkNotNull(registry.nodeType(type))
        val props = mcp.schemaOf(tool).path("properties").path("props")
        val listed =
            props
                .path("properties")
                .fieldNames()
                .asSequence()
                .toSet()
        assertEquals(nodeType.properties.map { it.name }.toSet(), listed)
        val required = props.path("required").map { it.asText() }.toSet()
        assertEquals(
            nodeType.properties
                .filter { it.required }
                .map { it.name }
                .toSet(),
            required,
        )
        nodeType.properties.filter { it.description != null }.forEach { property ->
            assertEquals(
                property.description,
                props
                    .path("properties")
                    .path(property.name)
                    .path("description")
                    .asText(),
            )
        }
        nodeType.properties.filter { it.enum != null }.forEach { property ->
            assertEquals(
                property.enum,
                props
                    .path("properties")
                    .path(property.name)
                    .path("enum")
                    .map { it.asText() },
            )
        }
    }

    @Then("the tool {string} offers every edge type the registry declares")
    fun theToolOffersEveryEdgeType(tool: String) {
        val offered =
            mcp
                .schemaOf(tool)
                .path("properties")
                .path("edgeTypes")
                .path("items")
                .path("enum")
                .map { it.asText() }
        assertEquals(registry.allEdgeTypes().map { it.name }.sorted(), offered.sorted())
    }

    @Then("the tool {string} offers every template the registry declares")
    fun theToolOffersEveryTemplate(tool: String) {
        val offered =
            mcp
                .schemaOf(tool)
                .path("properties")
                .path("template")
                .path("enum")
                .map { it.asText() }
        assertEquals(registry.templates.map { it.name }, offered)
    }

    @When("an MCP client calls {string} with:")
    fun anMcpClientCalls(
        tool: String,
        arguments: String,
    ) {
        mcp.call(tool, arguments)
    }

    @When("{string} with scopes {string} and roles {string} calls {string} with:")
    fun aUserCalls(
        subject: String,
        scopes: String,
        roles: String,
        tool: String,
        arguments: String,
    ) {
        mcp.call(tool, arguments, agents.user(subject, scopes, roles))
    }

    @Then("the tool succeeds")
    fun theToolSucceeds() {
        assertNotEquals(true, mcp.lastResult().isError(), mcp.lastText())
    }

    @Then("the tool result field {string} is {string}")
    fun theToolResultFieldIs(
        path: String,
        expected: String,
    ) {
        assertEquals(expected, mcp.lastStructured().dig(path).asText(), mcp.lastText())
    }

    @Then("the tool result has no field {string}")
    fun theToolResultHasNoField(path: String) {
        assertTrue(mcp.lastStructured().dig(path).isMissingNode, mcp.lastText())
    }

    @Then("the tool result lists the node {string}")
    fun theToolResultListsTheNode(id: String) {
        val ids =
            mcp
                .lastStructured()
                .path("result")
                .path("items")
                .map { it.path("id").asText() }
        assertTrue(id in ids, "$id not in $ids")
    }

    @Then("the tool result has {string} affected at confidence {double}")
    fun theToolResultHasAffected(
        id: String,
        confidence: Double,
    ) {
        val affected =
            mcp
                .lastStructured()
                .path("result")
                .path("affected")
                .firstOrNull { it.path("node").path("id").asText() == id }
                ?: error("$id not affected: ${mcp.lastText()}")
        assertEquals(confidence, affected.path("confidence").asDouble(), TOLERANCE)
        assertTrue(affected.path("path").size() > 0, "no path to $id")
    }

    @Then("the citations include {string}")
    fun theCitationsInclude(id: String) {
        val cited = mcp.lastStructured().path("citations").map { it.path("id").asText() }
        assertTrue(id in cited, "$id not cited in $cited")
    }

    @Then("the tool result names the owner {string}")
    fun theToolResultNamesTheOwner(team: String) {
        val owners =
            mcp
                .lastStructured()
                .path("result")
                .path("owners")
                .map { it.path("team").path("id").asText() }
        assertTrue(team in owners, "$team not in $owners")
    }

    @Then("the tool fails with an error starting {string}")
    fun theToolFailsWith(prefix: String) {
        assertEquals(true, mcp.lastResult().isError(), mcp.lastText())
        assertTrue(mcp.lastText().startsWith(prefix), mcp.lastText())
    }

    @Then("the tool error contains {string}")
    fun theToolErrorContains(text: String) {
        assertTrue(text in mcp.lastText(), mcp.lastText())
    }

    @Given("an agent {string} registered by a user and owned by {string}")
    fun anAgentIsRegistered(
        name: String,
        team: String,
    ) {
        world.post(
            "/api/v1/service-principals",
            mapOf("name" to name, "ownedBy" to team, "description" to "An agent the scenario uses", "kind" to "agent"),
        )
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
    }

    @Given("the agent {string} was deregistered")
    fun theAgentWasDeregistered(name: String) {
        world.delete("/api/v1/service-principals/$name")
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
    }

    @Given("the agent {string} holds the role {string}")
    fun theAgentHoldsTheRole(
        agent: String,
        role: String,
    ) {
        agents.giveRole(agent, role)
    }

    /**
     * An MCP initialize sent as the agent, by hand rather than through the SDK client, so the HTTP
     * refusal itself is what the scenario sees.
     */
    @When("the agent {string} lists the tools over MCP")
    fun theAgentListsTheToolsOverMcp(agent: String) {
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        headers.accept = listOf(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
        headers.set(HttpHeaders.AUTHORIZATION, agents.authorization(agent))
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
        val template = RestTemplate()
        template.errorHandler = NoErrors
        val response =
            template.exchange("${mcp.baseUrl()}${McpWorld.MCP_PATH}", HttpMethod.POST, HttpEntity(body, headers), String::class.java)
        refusal = response.statusCode.value() to objectMapper.readTree(response.body ?: "null")
    }

    @Then("the MCP request is refused with status {int} and error {string}")
    fun theMcpRequestIsRefused(
        status: Int,
        error: String,
    ) {
        val (actual, body) = checkNotNull(refusal)
        assertEquals(status, actual, body.toString())
        assertEquals(error, body.path("error").asText())
        assertFalse(body.has("result"))
    }

    private object NoErrors : org.springframework.web.client.ResponseErrorHandler {
        override fun hasError(response: org.springframework.http.client.ClientHttpResponse) = false
    }

    private companion object {
        const val UPSERT = "upsert_"
        const val TOLERANCE = 1e-9
    }
}
