package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.McpWorld
import com.repodatagraph.acceptance.support.RecordingFactStore
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.http.HttpMethod
import java.net.URLEncoder

/**
 * Agent proposals and their review (#74, ADR-0025): an agent registered as one, holding
 * `agent-curator`, proposes; a user holding `curator` accepts or rejects. Every request is made with
 * the token the step names, through the real security chain and the real policy, so a refusal here is
 * the policy's.
 */
class ProposalSteps(
    private val world: ApiWorld,
    private val agents: AgentWorld,
    private val mcp: McpWorld,
    private val objectMapper: ObjectMapper,
) {
    private var proposalId: String? = null
    private var rejectedId: String? = null
    private var lastProposal: Map<String, Any?>? = null

    @Given("an API key {string} with kind {string} and role {string}")
    fun anApiKey(
        name: String,
        kind: String,
        role: String,
    ) {
        world.post("/api/v1/nodes/Team", mapOf("props" to mapOf("name" to TEAM)))
        assertTrue(world.lastStatus() in setOf(201, 409), world.lastResponse().body)
        world.post(
            "/api/v1/service-principals",
            mapOf("name" to name, "ownedBy" to TEAM, "description" to "An agent that proposes facts", "kind" to kind),
        )
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
        agents.giveRole(name, role)
    }

    @Given("Repository {string} and Repository {string} exist")
    fun repositoriesExist(
        first: String,
        second: String,
    ) {
        listOf(first, second).forEach { key ->
            world.post(
                "/api/v1/nodes/Repository",
                mapOf(
                    "props" to
                        mapOf(
                            "url" to "https://$key",
                            "defaultBranch" to "main",
                            "topics" to emptyList<String>(),
                            "codeowners" to emptyList<String>(),
                        ),
                ),
            )
            assertEquals(201, world.lastStatus(), world.lastResponse().body)
        }
    }

    @When("copilot proposes the DEPENDS_ON edge from {string} to {string} with confidence {double} and rationale {string}")
    fun copilotProposesTheDependsOnEdge(
        from: String,
        to: String,
        confidence: Double,
        rationale: String,
    ) {
        propose(dependsOn(from, to, confidence, rationale))
    }

    @When("copilot proposes an edge with payload type {string} from {string} to {string}")
    fun copilotProposesAnEdge(
        type: String,
        fromId: String,
        toId: String,
    ) {
        propose(
            mapOf(
                "kind" to "edge",
                "payload" to mapOf("type" to type, "fromId" to fromId, "toId" to toId, "props" to emptyMap<String, Any?>()),
                "confidence" to 0.9,
                "rationale" to "a team file names it",
            ),
        )
    }

    @Given("the DEPENDS_ON proposal is pending")
    fun theDependsOnProposalIsPending() {
        propose(dependsOn(PAYMENTS, SHARED_LIB, 0.9, RATIONALE))
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
        assertEquals("pending", world.lastBody().path("status").asText())
    }

    @Given("the DEPENDS_ON proposal was rejected")
    fun theDependsOnProposalWasRejected() {
        theDependsOnProposalIsPending()
        aliceRejects("alice", "shared-lib is vendored, not depended on")
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
    }

    @When("copilot proposes the same proposal again")
    fun copilotProposesTheSameAgain() {
        propose(checkNotNull(lastProposal))
    }

    @When("copilot proposes the same proposal with force and evidence {string}")
    fun copilotProposesWithForce(evidence: String) {
        propose(checkNotNull(lastProposal) + ("evidence" to listOf(evidence)), force = true)
    }

    @When("{word} accepts the proposal")
    fun accepts(who: String) {
        world.exchangeAs(tokenOf(who), HttpMethod.POST, "/api/v1/proposals/${checkNotNull(proposalId)}/accept")
    }

    @When("{word} rejects the proposal with reason {string}")
    fun aliceRejects(
        who: String,
        reason: String,
    ) {
        rejectedId = checkNotNull(proposalId)
        world.exchangeAs(tokenOf(who), HttpMethod.POST, "/api/v1/proposals/$rejectedId/reject", mapOf("reason" to reason))
    }

    @When("copilot POSTs the same DEPENDS_ON edge to the edges API")
    fun copilotPostsToTheEdgesApi() {
        world.exchangeAs(
            agentToken(),
            HttpMethod.POST,
            "/api/v1/edges",
            mapOf(
                "type" to "DEPENDS_ON",
                "fromId" to "Repository:$PAYMENTS",
                "toId" to "Repository:$SHARED_LIB",
                "props" to mapOf("kind" to "library"),
            ),
        )
    }

    @When("alice lists the proposals with status {string} and type {string} proposed by {string}")
    fun aliceLists(
        status: String,
        type: String,
        proposedBy: String,
    ) {
        world.exchangeAs(
            tokenOf("alice"),
            HttpMethod.GET,
            "/api/v1/proposals?status=$status&type=$type&proposedBy=${URLEncoder.encode(proposedBy, Charsets.UTF_8)}",
        )
    }

    @Then("the response status is {int} and status is {string}")
    fun theResponseStatusAndStatus(
        status: Int,
        proposalStatus: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertEquals(proposalStatus, world.lastBody().path("status").asText(), world.lastResponse().body)
    }

    @Then("no DEPENDS_ON edge exists between the two repositories yet")
    fun noDependsOnEdgeYet() {
        assertTrue(dependsOnEdge() == null, "the proposal wrote the edge before anyone accepted it")
    }

    @Then("the proposal's provenance sourceSystem is {string} and inferred is true")
    fun theProposalsProvenance(sourceSystem: String) {
        val proposal = world.peek("/api/v1/proposals/${checkNotNull(proposalId)}")
        assertEquals(200, proposal.statusCode.value(), proposal.body)
        val provenance = readTree(proposal.body).path("provenance")
        assertEquals(sourceSystem, provenance.path("sourceSystem").asText(), proposal.body)
        assertTrue(provenance.path("inferred").asBoolean(false), proposal.body)
        assertEquals(proposalId, provenance.path("sourceId").asText(), proposal.body)
    }

    @Then("the response status is {int} with error {string} and an allowed list")
    fun theResponseHasErrorAndAllowedList(
        status: Int,
        error: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertEquals(error, world.lastBody().path("error").asText())
        assertTrue(world.lastBody().path("allowed").size() > 0, world.lastResponse().body)
    }

    @Then("the response status is {int} and the error names the field {string}")
    fun theErrorNamesTheField(
        status: Int,
        field: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        val fields = world.lastBody().path("errors").map { it.path("field").asText() }
        assertTrue(field in fields, "$field not in $fields")
    }

    @Then("a DEPENDS_ON edge exists with provenance sourceSystem {string} and confidence {double}")
    fun aDependsOnEdgeExists(
        sourceSystem: String,
        confidence: Double,
    ) {
        val edge = dependsOnEdge()
        assertNotNull(edge, "the accepted proposal wrote no edge")
        val provenance = edge!!.path("provenance")
        assertEquals(sourceSystem, provenance.path("sourceSystem").asText(), edge.toString())
        assertEquals(confidence, provenance.path("confidence").asDouble(), TOLERANCE)
        assertFalse(provenance.path("inferred").asBoolean(true), edge.toString())
    }

    @Then("an AuditEvent {string} with details.proposedBy {string} exists")
    fun anAuditEventExists(
        eventType: String,
        proposedBy: String,
    ) {
        val event =
            RecordingFactStore.recorded.lastOrNull { it.eventType == eventType && it.details["proposalId"] == proposalId }
                ?: error("no $eventType for $proposalId in ${RecordingFactStore.recorded}")
        assertEquals(proposedBy, event.details["proposedBy"])
        assertEquals(TARGET_KEY, event.details["targetKey"])
        assertEquals("user", event.details["subjectKind"])
    }

    @Then("the change feed holds a {string} event for the proposal")
    fun theChangeFeedHolds(op: String) {
        val id = rejectedId ?: checkNotNull(proposalId)
        val page = readTree(world.peek("/api/v1/changes?ops=$op").body)
        val events = page.path("items").filter { it.path("targetType").asText() == "Proposal" && it.path("targetKey").asText() == id }
        assertEquals(1, events.size, page.toString())
        assertEquals("alice", events.single().path("subjectId").asText())
    }

    @Then("the response status is {int} with error {string} and the reason {string}")
    fun theResponseHasErrorAndReason(
        status: Int,
        error: String,
        reason: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertEquals(error, world.lastBody().path("error").asText())
        assertEquals(reason, world.lastBody().path("reason").asText())
        assertEquals(rejectedId, world.lastBody().path("proposalId").asText())
    }

    @Then("the new proposal SUPERSEDES the rejected one")
    fun theNewProposalSupersedes() {
        val newId = world.lastBody().path("id").asText()
        assertTrue(newId.isNotBlank() && newId != rejectedId, world.lastResponse().body)
        assertEquals(rejectedId, world.lastBody().path("supersedes").asText(), world.lastResponse().body)
        val edges = readTree(world.peek("/api/v1/edges?nodeId=Proposal:$newId&direction=out&edgeType=SUPERSEDES").body)
        val targets = edges.path("items").map { it.path("other").path("id").asText() }
        assertEquals(listOf("Proposal:$rejectedId"), targets, edges.toString())
        val old = readTree(world.peek("/api/v1/proposals/$rejectedId").body)
        assertEquals("superseded", old.path("status").asText(), old.toString())
    }

    @Then("the response status is {int} with error {string} naming the pending proposal")
    fun theResponseNamesThePendingProposal(
        status: Int,
        error: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertEquals(error, world.lastBody().path("error").asText())
        assertEquals(proposalId, world.lastBody().path("existingId").asText())
    }

    @Then("the list holds the DEPENDS_ON proposal with its rationale")
    fun theListHoldsTheProposal() {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val items = world.lastBody().path("items")
        assertEquals(listOf(proposalId), items.map { it.path("id").asText() }, world.lastResponse().body)
        assertEquals(RATIONALE, items[0].path("rationale").asText())
        assertEquals("DEPENDS_ON", items[0].path("payload").path("type").asText())
    }

    @Then("the list is empty")
    fun theListIsEmpty() {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertEquals(0, world.lastBody().path("items").size(), world.lastResponse().body)
    }

    @When("the agent {string} lists the tools over MCP with its role")
    fun theAgentListsTheToolsWithItsRole(agent: String) {
        mcp.listTools(agents.authorization(agent, WRITE_SCOPES))
    }

    @When("the agent {string} calls {string} with the DEPENDS_ON edge")
    fun theAgentCallsWithTheEdge(
        agent: String,
        tool: String,
    ) {
        val arguments =
            """
            {"kind": "edge",
             "payload": {"type": "DEPENDS_ON", "fromId": "Repository:$PAYMENTS", "toId": "Repository:$SHARED_LIB",
                         "props": {"kind": "library", "manifest": "build.gradle.kts"}},
             "confidence": 0.9, "rationale": "$RATIONALE", "evidence": ["build.gradle.kts:42"]}
            """.trimIndent()
        mcp.call(tool, arguments, agents.authorization(agent, WRITE_SCOPES))
    }

    @Then("the tools do not include {string}")
    fun theToolsDoNotInclude(name: String) {
        assertFalse(name in mcp.names(), "$name listed in ${mcp.names()}")
    }

    private fun dependsOn(
        from: String,
        to: String,
        confidence: Double,
        rationale: String,
    ): Map<String, Any?> =
        mapOf(
            "kind" to "edge",
            "payload" to
                mapOf(
                    "type" to "DEPENDS_ON",
                    "fromId" to "Repository:$from",
                    "toId" to "Repository:$to",
                    "props" to mapOf("kind" to "library", "manifest" to "build.gradle.kts"),
                ),
            "confidence" to confidence,
            "rationale" to rationale,
            "evidence" to listOf("build.gradle.kts:42"),
        )

    private fun propose(
        body: Map<String, Any?>,
        force: Boolean = false,
    ) {
        lastProposal = body
        world.exchangeAs(agentToken(), HttpMethod.POST, "/api/v1/proposals" + if (force) "?force=true" else "", body)
        if (world.lastStatus() == 201) proposalId = world.lastBody().path("id").asText()
    }

    private fun agentToken(): String = agents.authorization(AGENT, WRITE_SCOPES)

    private fun tokenOf(who: String): String = if (who == AGENT) agentToken() else agents.userAuthorization(who) ?: error("no user $who")

    /** The DEPENDS_ON from payments to shared-lib as the edges API reads it, or null. */
    private fun dependsOnEdge(): JsonNode? {
        val edges = readTree(world.peek("/api/v1/edges?nodeId=Repository:$PAYMENTS&direction=out&edgeType=DEPENDS_ON").body)
        return edges.path("items").firstOrNull { it.path("other").path("id").asText() == "Repository:$SHARED_LIB" }
    }

    private fun readTree(body: String?): JsonNode = objectMapper.readTree(body ?: "null")

    private companion object {
        const val AGENT = "copilot"
        const val TEAM = "platform-team"
        const val PAYMENTS = "github.com/acme/payments"
        const val SHARED_LIB = "github.com/acme/shared-lib"
        const val TARGET_KEY = "DEPENDS_ON:Repository:$PAYMENTS>Repository:$SHARED_LIB"
        const val RATIONALE = "declared in build.gradle.kts line 42"
        const val WRITE_SCOPES = "graph:read graph:write"
        const val TOLERANCE = 1e-9
    }
}
