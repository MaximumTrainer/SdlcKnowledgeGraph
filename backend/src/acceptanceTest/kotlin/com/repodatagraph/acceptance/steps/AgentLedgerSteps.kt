package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.McpWorld
import com.repodatagraph.application.agents.AgentRunService
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.http.HttpMethod
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The agent decision ledger (#78, ADR-0026): runs, the decisions recorded in them with the facts
 * they cited, the outcomes linked to them by correlation id, and the reads that show them. Every
 * request is made with the token the step names, through the real security chain and policy.
 *
 * A scenario names a decision's correlation id ("d-123") for readability; the API mints the real one,
 * so the steps keep the one alias to the decisionRef it stands for.
 */
class AgentLedgerSteps(
    private val world: ApiWorld,
    private val agents: AgentWorld,
    private val mcp: McpWorld,
    private val runs: AgentRunService,
    private val neo4jClient: Neo4jClient,
    private val objectMapper: ObjectMapper,
) {
    private var runId: String? = null
    private var decisionId: String? = null
    private val refs = mutableMapOf<String, String>()
    private var deploymentId: String? = null

    @When("copilot POSTs \\/api\\/v1\\/agent-runs with goal {string} and host {string}")
    fun copilotStartsARun(
        goal: String,
        host: String,
    ) {
        world.exchangeAs(agent(AGENT), HttpMethod.POST, RUNS, mapOf("goal" to goal, "host" to host))
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
        runId = world.lastBody().path("id").asText()
    }

    @Given("copilot has an open run")
    fun copilotHasAnOpenRun() {
        copilotStartsARun("bump shared-lib in payments", "github-actions")
    }

    @When("copilot POSTs a decision to act {string} on {string} with rationale {string} citing {string} from {string}")
    fun copilotPostsADecision(
        action: String,
        target: String,
        rationale: String,
        cited: String,
        query: String,
    ) {
        decide(
            mapOf(
                "kind" to "act",
                "action" to action,
                "target" to target,
                "rationale" to rationale,
                "cites" to listOf(mapOf("nodeId" to cited, "query" to query)),
                "riskAssessment" to mapOf("blastRadiusNodes" to 1, "maxConfidence" to 0.95, "minConfidence" to 0.95, "truncated" to false),
            ),
        )
    }

    @Then("the response status is {int} with a decisionRef")
    fun theResponseHasADecisionRef(status: Int) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertTrue(
            world
                .lastBody()
                .path("decisionRef")
                .asText()
                .isNotBlank(),
            world.lastResponse().body,
        )
        assertEquals("Sdlc-Decision: ${world.lastBody().path("decisionRef").asText()}", world.lastBody().path("trailer").asText())
    }

    @Then("the decision's citation of {string} has confidenceSeen {double} and query {string}")
    fun theCitationHas(
        nodeId: String,
        confidence: Double,
        query: String,
    ) {
        val citation = decision().path("cites").firstOrNull { it.path("nodeId").asText() == nodeId }
        assertNotNull(citation, "no citation of $nodeId in ${decision()}")
        assertEquals(confidence, citation!!.path("confidenceSeen").asDouble(), TOLERANCE)
        assertEquals(query, citation.path("query").asText())
        assertTrue(citation.path("observedAtSeen").asText().isNotBlank(), citation.toString())
    }

    @Then("the response status is {int} and missing names {string}")
    fun theResponseNamesMissing(
        status: Int,
        nodeId: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertTrue(world.lastBody().path("missing").any { it.asText() == nodeId }, world.lastResponse().body)
    }

    @When("{word} POSTs \\/graphql\\/agent nodeNeighbourhood for {string} with header X-Sdlc-Run-Id set to the run")
    fun postsWhoOwnsInTheRun(
        who: String,
        nodeId: String,
    ) {
        // nodeNeighbourhood reads only fields the policy filters, so an agent-reader may run it (ADR-0020).
        val body = mapOf("id" to "nodeNeighbourhood", "variables" to mapOf("id" to nodeId))
        world.exchangeAs(agent(who), HttpMethod.POST, "/graphql/agent", body, mapOf(RUN_HEADER to checkNotNull(runId)))
    }

    @When("copilot records a decision with cites {string}")
    fun copilotRecordsWithCites(cites: String) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        decide(mapOf("kind" to "act", "action" to "open-pr", "target" to "Repository:$PAYMENTS", "rationale" to "owned", "cites" to cites))
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
    }

    @Then("the decision CITES {string}")
    fun theDecisionCites(nodeId: String) {
        assertTrue(decision().path("cites").any { it.path("nodeId").asText() == nodeId }, decision().toString())
    }

    @When("alice POSTs \\/api\\/v1\\/agent-runs")
    fun alicePostsARun() {
        val alice = agents.userAuthorization("alice") ?: error("no user alice")
        world.exchangeAs(alice, HttpMethod.POST, RUNS, mapOf("goal" to "do something", "host" to "laptop"))
    }

    @When("copilot finishes the run with status {string}")
    fun copilotFinishes(status: String) {
        world.exchangeAs(agent(AGENT), HttpMethod.POST, "$RUNS/${checkNotNull(runId)}/finish", mapOf("status" to status))
    }

    @Then("the response status is {int} and the run's status is {string}")
    fun theRunsStatusIs(
        status: Int,
        runStatus: String,
    ) {
        assertEquals(status, world.lastStatus(), world.lastResponse().body)
        assertEquals(runStatus, world.lastBody().path("status").asText(), world.lastResponse().body)
        assertTrue(
            world
                .lastBody()
                .path("finishedAt")
                .asText()
                .isNotBlank(),
            world.lastResponse().body,
        )
    }

    @Given("a decision with decisionRef {string} acted on the payments repository")
    fun aDecisionActedOnPayments(alias: String) {
        copilotHasAnOpenRun()
        copilotPostsADecision("open-pr", "Repository:$PAYMENTS", "1 dependent, confidence 0.95", "Repository:$SHARED_LIB", "blastRadius")
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
        refs[alias] = world.lastBody().path("decisionRef").asText()
    }

    @When("a deployment is ingested for an artifact built from {string} with decisionRef {string} and status {string}")
    fun aDeploymentIsIngested(
        repository: String,
        alias: String,
        status: String,
    ) {
        ingest(repository, status, mapOf("decisionRef" to (refs[alias] ?: alias)))
    }

    @Given("a deployment was ingested for an artifact built from {string} with decisionRef {string} and status {string}")
    fun aDeploymentWasIngested(
        repository: String,
        alias: String,
        status: String,
    ) {
        aDeploymentIsIngested(repository, alias, status)
        theDeploymentHasAnOutcome(if (status == "FAILED") "deployment.failed" else "deployment.succeeded")
    }

    @When("a deployment is ingested for an artifact built from {string} with trailer {string} for {string} and status {string}")
    fun aDeploymentIsIngestedWithATrailer(
        repository: String,
        trailer: String,
        alias: String,
        status: String,
    ) {
        val message = "Bump shared-lib\n\nOpened by copilot.\n\n$trailer: ${refs.getValue(alias)}\n"
        ingest(repository, status, mapOf("commitMessage" to message))
    }

    @Then("the Deployment has an OUTCOME_OF edge to the decision with outcomeKind {string}")
    fun theDeploymentHasAnOutcome(kind: String) {
        val deployment = checkNotNull(deploymentId)
        // The outcome is linked as the connector writes the deployment; polled rather than assumed.
        val linked =
            eventually {
                neo4jClient
                    .query(
                        """
                        MATCH (:Deployment { id: ${'$'}deployment })-[o:OUTCOME_OF]->(d:Decision { key: ${'$'}decision })
                        RETURN o.outcomeKind AS kind
                        """.trimIndent(),
                    ).bindAll(mapOf("deployment" to deployment, "decision" to checkNotNull(decisionId)))
                    .fetchAs(String::class.java)
                    .one()
                    .orElse(null)
            }
        assertEquals(kind, linked)
    }

    @Then("the metric {string} is at least {int}")
    fun theMetricIsAtLeast(
        name: String,
        minimum: Int,
    ) {
        val total =
            world
                .peek("/actuator/prometheus")
                .body
                .orEmpty()
                .lines()
                .filter { it.startsWith(name) }
                .sumOf { it.substringAfterLast(' ').toDouble() }
        assertTrue(total >= minimum, "$name is $total")
    }

    @When("I GET \\/api\\/v1\\/graph\\/agent-activity?nodeId=Repository:github.com\\/acme\\/payments")
    fun iGetTheAgentActivity() {
        world.get("/api/v1/graph/agent-activity?nodeId=Repository:$PAYMENTS")
    }

    @Then("items contains the {string} decision by {string} with one outcome {string}")
    fun itemsContainTheDecision(
        action: String,
        agent: String,
        outcome: String,
    ) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val item = world.lastBody().path("items").firstOrNull { it.path("decision").path("action").asText() == action }
        assertNotNull(item, world.lastResponse().body)
        assertEquals(agent, item!!.path("run").path("agentId").asText())
        assertEquals(1, item.path("outcomes").size(), item.toString())
        assertEquals(outcome, item.path("outcomes")[0].path("outcomeKind").asText())
        assertEquals(1, item.path("citedCount").asInt(), item.toString())
    }

    @When("I ask why the ingested deployment failed")
    fun iAskWhyTheIngestedDeploymentFailed() {
        world.getExpanding("/api/v1/graph/why-failed?deploymentId={id}", checkNotNull(deploymentId))
    }

    @Then("precedingDecisions contains the {string} decision with rationale {string}")
    fun precedingDecisionsContain(
        action: String,
        rationale: String,
    ) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val decision =
            world.lastBody().path("precedingDecisions").firstOrNull { it.path("action").asText() == action }
        assertNotNull(decision, world.lastResponse().body)
        assertEquals(rationale, decision!!.path("rationale").asText())
        assertEquals(AGENT, decision.path("agentId").asText())
        assertEquals("deployment.failed", decision.path("outcomes")[0].path("outcomeKind").asText(), decision.toString())
    }

    @When("I GET \\/api\\/v1\\/agent-runs?agentId=copilot")
    fun iListTheRuns() {
        world.get("$RUNS?agentId=$AGENT")
    }

    @Then("the runs list holds the run with status {string} and {int} decision")
    fun theRunsListHoldsTheRun(
        status: String,
        decisions: Int,
    ) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val run = world.lastBody().path("items").firstOrNull { it.path("id").asText() == runId }
        assertNotNull(run, world.lastResponse().body)
        assertEquals(status, run!!.path("status").asText())
        assertEquals(decisions, run.path("decisionCount").asInt())
        assertEquals("github-actions", run.path("host").asText())
    }

    @When("I GET the run")
    fun iGetTheRun() {
        world.get("$RUNS/${checkNotNull(runId)}")
    }

    @Then("the run holds the {string} decision")
    fun theRunHoldsTheDecision(action: String) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertTrue(world.lastBody().path("decisions").any { it.path("action").asText() == action }, world.lastResponse().body)
    }

    @When("the agent {string} starts a run over MCP with goal {string}")
    fun theAgentStartsARunOverMcp(
        agent: String,
        goal: String,
    ) {
        mcp.call("start_run", objectMapper.writeValueAsString(mapOf("goal" to goal)), agents.authorization(agent))
        runId =
            mcp
                .lastStructured()
                .path("result")
                .path("runId")
                .asText()
                .ifBlank { error("start_run answered no runId: ${mcp.lastText()}") }
    }

    @When("the agent {string} records over MCP a decision to act {string} on {string} citing {string}")
    fun theAgentRecordsOverMcp(
        agent: String,
        action: String,
        target: String,
        cited: String,
    ) {
        val arguments =
            mapOf(
                "runId" to runId,
                "kind" to "act",
                "action" to action,
                "target" to target,
                "rationale" to "1 dependent",
                "cites" to listOf(mapOf("nodeId" to cited, "query" to "blast_radius")),
            )
        mcp.call("record_decision", objectMapper.writeValueAsString(arguments), agents.authorization(agent))
    }

    @Then("the tool result field {string} starts with {string}")
    fun theToolResultFieldStartsWith(
        path: String,
        prefix: String,
    ) {
        val value = path.split('.').fold(mcp.lastStructured()) { node, field -> node.path(field) }.asText()
        assertTrue(value.startsWith(prefix), mcp.lastText())
    }

    @When("the agent {string} finishes the run over MCP with status {string}")
    fun theAgentFinishesOverMcp(
        agent: String,
        status: String,
    ) {
        mcp.call("finish_run", objectMapper.writeValueAsString(mapOf("runId" to runId, "status" to status)), agents.authorization(agent))
    }

    @Given("a run started 7 hours ago with run-timeout PT6H")
    fun aRunStartedSevenHoursAgo() {
        copilotHasAnOpenRun()
        neo4jClient
            .query("MATCH (r:AgentRun { key: ${'$'}id }) SET r.startedAt = ${'$'}startedAt")
            .bindAll(mapOf("id" to checkNotNull(runId), "startedAt" to Instant.now().minus(Duration.ofHours(7)).toString()))
            .run()
    }

    @When("the abandonment job runs")
    fun theAbandonmentJobRuns() {
        runs.abandonStale()
    }

    @Then("the run's status is {string}")
    fun theRunsStatusIsNow(status: String) {
        val run = world.peek("$RUNS/${checkNotNull(runId)}")
        assertEquals(200, run.statusCode.value(), run.body)
        assertEquals(status, objectMapper.readTree(run.body).path("status").asText(), run.body)
    }

    private fun decide(body: Map<String, Any?>) {
        world.exchangeAs(agent(AGENT), HttpMethod.POST, "$RUNS/${checkNotNull(runId)}/decisions", body)
        if (world.lastStatus() == 201) decisionId = world.lastBody().path("id").asText()
    }

    /** The decision just recorded, as its run reads it back. */
    private fun decision(): JsonNode {
        val run = world.peek("$RUNS/${checkNotNull(runId)}")
        assertEquals(200, run.statusCode.value(), run.body)
        return objectMapper
            .readTree(run.body)
            .path("decisions")
            .firstOrNull { it.path("id").asText() == decisionId } ?: error("no decision $decisionId in ${run.body}")
    }

    private fun ingest(
        repository: String,
        status: String,
        extra: Map<String, Any?>,
    ) {
        val report =
            mapOf(
                "repository" to "https://$repository",
                "commitSha" to UUID.randomUUID().toString().replace("-", ""),
                "artifacts" to listOf(mapOf("name" to "ghcr.io/acme/payments", "digest" to "sha256:${UUID.randomUUID()}", "tag" to "v1")),
                "environment" to "production",
                "status" to status,
                "deployedAt" to Instant.now().toString(),
                "deployedBy" to "copilot",
                "runUrl" to "https://github.com/acme/payments/actions/runs/${System.nanoTime()}",
                "pipeline" to mapOf("provider" to "github-actions", "workflowPath" to ".github/workflows/deploy.yml"),
            ) + extra
        world.postSigned(INGEST, objectMapper.writeValueAsString(report), mapOf("Authorization" to "Bearer $INGEST_TOKEN"))
        assertEquals(202, world.lastStatus(), world.lastResponse().body)
        deploymentId = world.lastBody().path("deploymentIds")[0].asText()
    }

    private fun agent(name: String): String = agents.authorization(name)

    private fun <T> eventually(read: () -> T?): T? {
        val deadline = Instant.now().plus(Duration.ofSeconds(POLL_SECONDS))
        while (true) {
            read()?.let { return it }
            if (Instant.now().isAfter(deadline)) return null
            Thread.sleep(POLL_MILLIS)
        }
    }

    private companion object {
        const val AGENT = "copilot"
        const val PAYMENTS = "github.com/acme/payments"
        const val SHARED_LIB = "github.com/acme/shared-lib"
        const val RUNS = "/api/v1/agent-runs"
        const val RUN_HEADER = "X-Sdlc-Run-Id"
        const val INGEST = "/api/v1/ingest/deployment"
        const val INGEST_TOKEN = "test-ingest-token"
        const val TOLERANCE = 1e-9
        const val POLL_SECONDS = 10L
        const val POLL_MILLIS = 100L
    }
}
