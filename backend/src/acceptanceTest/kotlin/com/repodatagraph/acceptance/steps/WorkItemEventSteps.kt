package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.FakeReceiver
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.http.HttpMethod
import java.time.Duration
import java.time.Instant

/**
 * The derived lifecycle events (#89, ADR-0024): work items made live and regressed by deployments,
 * failed deployments naming what they carried, and deployments whose lineage is unknown, read from
 * the change feed of #76 and from the work item's status.
 *
 * Every fact is written through the API a connector or a person would use: the generic node and
 * edge endpoints, and the deployment ingest for the scenario about provenance. The change and the
 * work item come from [ChangeLineageSteps]' step, keyed as the identity rules key them.
 *
 * Derivation runs after the deployment's write commits, from the change log in order, so a step that
 * says what the feed does *not* hold first waits until derivation has read the log up to where it
 * stood: the one thing these steps read under the API, since no endpoint says how far it has got.
 */
class WorkItemEventSteps(
    private val world: ApiWorld,
    private val agents: AgentWorld,
    private val neo4jClient: Neo4jClient,
    private val objectMapper: ObjectMapper,
) {
    private val artifacts = mutableMapOf<String, String>()
    private var deployments = 0
    private var lastDeployment: Deployed? = null
    private var lastEvent: JsonNode? = null
    private var workItemUri: String? = null

    /** One deployment as it was written, so the same upsert can be applied again. */
    private data class Deployed(
        val id: String,
        val props: Map<String, Any?>,
        val artifactId: String,
        val environmentId: String,
    )

    @Given("Artifact {string} CONTAINS Change {string}")
    fun artifactContainsChange(
        reference: String,
        sha: String,
    ) {
        edge("CONTAINS", artifact(reference), "Change:$REPOSITORY@$sha")
    }

    @Given("Artifact {string} does not contain Change {string}")
    fun artifactDoesNotContainChange(
        reference: String,
        sha: String,
    ) {
        // Another change, so the artifact's lineage is known and simply lacks this one.
        check(sha != OTHER_SHA) { "the other change must not be $sha" }
        created("Change", mapOf("sha" to OTHER_SHA, "repositoryKey" to REPOSITORY, "committedAt" to COMMITTED_AT))
        edge("CONTAINS", artifact(reference), "Change:$REPOSITORY@$OTHER_SHA")
    }

    @Given("Artifact {string} has no CONTAINS edges")
    fun artifactHasNoContainsEdges(reference: String) {
        artifact(reference)
    }

    @Given("Environment {string} has tier {string}")
    fun environmentHasTier(
        name: String,
        tier: String,
    ) {
        created("Environment", mapOf("name" to name, "type" to name, "tier" to tier))
    }

    @When("a Deployment of {string} to {string} with status {string} is upserted")
    fun aDeploymentIsUpserted(
        reference: String,
        environment: String,
        status: String,
    ) {
        val props =
            mapOf(
                "deployedAt" to BASE.plus(Duration.ofMinutes((++deployments).toLong())).toString(),
                "status" to STATUSES.getValue(status),
            )
        val artifactId = artifact(reference)
        val environmentId = environment(environment)
        val artifactKey = artifactId.substringAfter(':')
        val environmentKey = environmentId.substringAfter(':')
        val deployment =
            Deployed(
                id = "",
                props =
                    props +
                        mapOf(
                            "artifactKey" to artifactKey,
                            "environmentKey" to environmentKey,
                            "artifactId" to artifactKey,
                            "environmentId" to environmentKey,
                        ),
                artifactId = artifactId,
                environmentId = environmentId,
            )
        lastDeployment = deployment.copy(id = upsert(deployment))
    }

    @Given("a Deployment of {string} to {string} with status {string} has been upserted")
    fun aDeploymentHasBeenUpserted(
        reference: String,
        environment: String,
        status: String,
    ) {
        aDeploymentIsUpserted(reference, environment, status)
        derivationCaughtUp()
    }

    @Given("{string} is live in {string}")
    fun isLiveIn(
        reference: String,
        environment: String,
    ) {
        aDeploymentIsUpserted(reference, environment, "succeeded")
        theFeedContainsOneEvent("work_item.live", WORK_ITEM, environment)
    }

    @When("the same Deployment upsert is applied again")
    fun theSameUpsertIsAppliedAgain() {
        upsert(checkNotNull(lastDeployment) { "no deployment has been upserted yet" })
    }

    @When("the pipeline reports {string} deployed to {string} with status {string} from run {string}")
    fun thePipelineReports(
        reference: String,
        environment: String,
        status: String,
        runUrl: String,
    ) {
        artifact(reference)
        val report =
            mapOf(
                "repository" to REPOSITORY,
                "commitSha" to "a1b2c3",
                "artifacts" to listOf(mapOf("name" to "$REGISTRY/$NAME", "tag" to reference.substringAfter(':'))),
                "environment" to environment,
                "status" to status,
                "deployedAt" to BASE.plus(Duration.ofMinutes((++deployments).toLong())).toString(),
                "deployedBy" to "dan",
                "runUrl" to runUrl,
                "pipeline" to mapOf("provider" to "github-actions", "workflowPath" to ".github/workflows/deploy.yml"),
            )
        world.postSigned(INGEST, objectMapper.writeValueAsString(report), mapOf("Authorization" to "Bearer $INGEST_TOKEN"))
        assertEquals(ACCEPTED, world.lastStatus(), world.lastResponse().body)
    }

    @Then("the change feed contains one {string} event for {string} in {string}")
    fun theFeedContainsOneEvent(
        op: String,
        uri: String,
        environment: String,
    ) {
        workItemUri = uri
        val matching = { events(op).filter { it.text("workItemUri") == uri && it.text("environmentKey") == environment } }
        await().pollInSameThread().atMost(DERIVED).until { matching().isNotEmpty() }
        derivationCaughtUp()
        val found = matching()
        assertEquals(1, found.size, found.toString())
        lastEvent = found.single()
    }

    @Then("that event names the change {string}, the deployment, tier {string} and status {string}")
    fun thatEventNames(
        sha: String,
        tier: String,
        status: String,
    ) {
        val event = checkNotNull(lastEvent)
        assertEquals("ExternalWorkItem", event.text("targetType"), event.toString())
        assertEquals(workItemUri, event.text("targetKey"), event.toString())
        assertEquals(sha, event.text("changeSha"), event.toString())
        assertEquals(lastDeployment?.id, event.text("deploymentId"), event.toString())
        assertEquals(tier, event.text("environmentTier"), event.toString())
        assertEquals(status, event.text("status"), event.toString())
        assertTrue(event.text("eventId").orEmpty().matches(SHA256), "eventId is not a sha256: $event")
    }

    @Then("that event has sourceSystem {string}, a syncRunId and sourceId {string}")
    fun thatEventHasProvenance(
        sourceSystem: String,
        sourceId: String,
    ) {
        val event = checkNotNull(lastEvent)
        assertEquals(sourceSystem, event.text("sourceSystem"), event.toString())
        assertTrue(event.text("syncRunId").orEmpty().isNotBlank(), "no syncRunId: $event")
        assertEquals(sourceId, event.text("sourceId"), event.toString())
    }

    @Then("the change feed still contains exactly one {string} event for that work item")
    fun theFeedStillContainsExactlyOne(op: String) {
        derivationCaughtUp()
        val found = events(op).filter { it.text("workItemUri") == WORK_ITEM }
        assertEquals(1, found.size, found.toString())
    }

    @Then("the change feed contains one {string} event listing work item {string}")
    fun theFeedContainsOneEventListing(
        op: String,
        uri: String,
    ) {
        await().pollInSameThread().atMost(DERIVED).until { events(op).isNotEmpty() }
        derivationCaughtUp()
        val found = events(op)
        assertEquals(1, found.size, found.toString())
        assertEquals(listOf(uri), found.single().path("workItems").map { it.asText() }, found.toString())
        assertEquals(lastDeployment?.id, found.single().text("deploymentId"), found.toString())
    }

    @Then("the change feed contains no {string} event")
    fun theFeedContainsNoEvent(op: String) {
        derivationCaughtUp()
        assertEquals(emptyList<JsonNode>(), events(op))
    }

    @Then("the change feed contains one {string} event and no {string} events")
    fun theFeedContainsOneEventAndNoOthers(
        op: String,
        excluded: String,
    ) {
        await().pollInSameThread().atMost(DERIVED).until { events(op).isNotEmpty() }
        derivationCaughtUp()
        assertEquals(1, events(op).size, events(op).toString())
        val prefix = excluded.removeSuffix("*")
        assertEquals(emptyList<JsonNode>(), all().filter { it.text("op").orEmpty().startsWith(prefix) })
    }

    @When("I GET \\/api\\/v1\\/work-items\\/status for {string}")
    fun iGetTheStatus(uri: String) {
        world.getExpanding("/api/v1/work-items/status?uri={uri}", uri)
    }

    @Then("GET \\/api\\/v1\\/work-items\\/status for {string} shows {string}: {string}")
    fun theStatusShows(
        uri: String,
        environment: String,
        state: String,
    ) {
        derivationCaughtUp()
        iGetTheStatus(uri)
        assertEquals(OK, world.lastStatus(), world.lastResponse().body)
        assertEquals(uri, world.lastBody().path("workItem").text("uri"), world.lastResponse().body)
        val entry =
            world.lastBody().path("environments").firstOrNull { it.path("environment").text("key") == environment }
                ?: error("no $environment in ${world.lastResponse().body}")
        assertEquals(state, entry.text("state"), world.lastResponse().body)
    }

    @When("I GET the change feed with ops {string} and environmentTiers {string}")
    fun iGetTheFeedWith(
        ops: String,
        tiers: String,
    ) {
        derivationCaughtUp()
        world.get("/api/v1/changes?cursor=0&limit=1000&ops=$ops&environmentTiers=$tiers")
        assertEquals(OK, world.lastStatus(), world.lastResponse().body)
    }

    @Then("every event returned is a {string} event in tier {string}, and there is one")
    fun everyEventIs(
        op: String,
        tier: String,
    ) {
        val items = world.lastBody().path("items").toList()
        assertEquals(1, items.size, world.lastResponse().body)
        assertEquals(op, items.single().text("op"), world.lastResponse().body)
        assertEquals(tier, items.single().text("environmentTier"), world.lastResponse().body)
    }

    @Given("an outbound webhook subscribed to {string} with environmentTier {string}")
    fun anOutboundWebhookSubscribed(
        op: String,
        tier: String,
    ) {
        environment("staging")
        val ops = agents.user(SUBSCRIBER, "graph:read graph:write", "operator")
        val body =
            mapOf(
                "name" to "lifecycle-hook",
                "url" to FakeReceiver.url,
                "filters" to mapOf("ops" to listOf(op), "environmentTiers" to listOf(tier)),
            )
        val response = world.exchangeAs(ops, HttpMethod.POST, SUBSCRIPTIONS, body)
        assertEquals(CREATED, response.statusCode.value(), response.body)
        FakeReceiver.reset()
    }

    @When("a work item goes live in {string}")
    fun aWorkItemGoesLiveIn(environment: String) {
        aDeploymentIsUpserted("payments:1.4.0", environment, "succeeded")
        theFeedContainsOneEvent("work_item.live", WORK_ITEM, environment)
    }

    @When("it goes live in {string}")
    fun itGoesLiveIn(environment: String) {
        aWorkItemGoesLiveIn(environment)
    }

    @Then("no webhook delivery is made")
    fun noWebhookDeliveryIsMade() {
        await()
            .pollInSameThread()
            .during(QUIET)
            .atMost(QUIET.plusSeconds(2))
            .until { FakeReceiver.requests().isEmpty() }
    }

    @Then("one webhook delivery is made, carrying only the {string} event in {string}")
    fun oneWebhookDeliveryIsMade(
        op: String,
        environment: String,
    ) {
        await().pollInSameThread().atMost(DERIVED).until { FakeReceiver.requests().isNotEmpty() }
        await()
            .pollInSameThread()
            .during(QUIET)
            .atMost(QUIET.plusSeconds(2))
            .until { FakeReceiver.requests().size == 1 }
        val events = objectMapper.readTree(FakeReceiver.requests().single().bodyAsString).path("events").toList()
        assertEquals(1, events.size, events.toString())
        assertEquals(op, events.single().text("op"), events.toString())
        assertEquals(environment, events.single().text("environmentKey"), events.toString())
        assertEquals(WORK_ITEM, events.single().text("workItemUri"), events.toString())
    }

    /**
     * Writes the deployment and links it as the deployment ingest does; returns its id. Once it has
     * an id, the same properties are written to it again.
     */
    private fun upsert(deployment: Deployed): String {
        val id = if (deployment.id.isEmpty()) created("Deployment", deployment.props) else replaced(deployment)
        edge("DEPLOYED_TO", deployment.artifactId, id)
        edge("TO_ENVIRONMENT", id, deployment.environmentId)
        return id
    }

    /** `payments:1.4.0` as the Artifact ghcr.io/acme/payments at version 1.4.0, created once. */
    private fun artifact(reference: String): String =
        artifacts.getOrPut(reference) {
            created(
                "Artifact",
                mapOf(
                    "registry" to REGISTRY,
                    "name" to NAME,
                    "version" to reference.substringAfter(':'),
                    "artifactType" to "container-image",
                ),
            )
        }

    /** The environment's id, creating it, without a tier, only if it does not exist yet. */
    private fun environment(name: String): String {
        val existing = world.peek("/api/v1/nodes/Environment/$name")
        return if (existing.statusCode.value() == OK) "Environment:$name" else created("Environment", mapOf("name" to name, "type" to name))
    }

    private fun created(
        type: String,
        props: Map<String, Any?>,
    ): String {
        world.post("/api/v1/nodes/$type", mapOf("props" to props))
        assertTrue(world.lastStatus() in SUCCESSFUL) { "creating $type: ${world.lastResponse().body}" }
        return world.lastBody().path("id").asText()
    }

    private fun replaced(deployment: Deployed): String {
        world.putExpanding(
            "/api/v1/nodes/Deployment/by-key?key={key}",
            mapOf("props" to deployment.props),
            deployment.id.substringAfter(':'),
        )
        assertTrue(world.lastStatus() in SUCCESSFUL) { "replacing Deployment: ${world.lastResponse().body}" }
        return deployment.id
    }

    private fun edge(
        type: String,
        fromId: String,
        toId: String,
    ) {
        world.post("/api/v1/edges", mapOf("type" to type, "fromId" to fromId, "toId" to toId))
        assertTrue(world.lastStatus() in SUCCESSFUL) { "linking $type: ${world.lastResponse().body}" }
    }

    /** Every event in the log, read from its start as the suite's principal. */
    private fun all(): List<JsonNode> {
        val page = world.peek("/api/v1/changes?cursor=0&limit=1000")
        assertEquals(OK, page.statusCode.value(), page.body)
        return objectMapper.readTree(page.body).path("items").toList()
    }

    private fun events(op: String): List<JsonNode> = all().filter { it.text("op") == op }

    /**
     * Waits until derivation has read the log up to where it stands now. The position is kept on the
     * log's counter node, which "the change log is empty" removes with the log, so it starts again
     * with it.
     */
    private fun derivationCaughtUp() {
        val head = feed("sequence")
        await().pollInSameThread().atMost(DERIVED).until { feed("derivedThrough") >= head }
    }

    private fun feed(property: String): Long =
        neo4jClient
            .query("OPTIONAL MATCH (f:ChangeFeed { key: 'changefeed' }) RETURN coalesce(f.$property, 0) AS value")
            .fetch()
            .one()
            .map { (it["value"] as Number).toLong() }
            .orElse(0L)

    private fun JsonNode.text(field: String): String? = path(field).takeIf { it.isValueNode }?.asText()

    private companion object {
        const val REPOSITORY = "github.com/acme/payments"
        const val REGISTRY = "ghcr.io"
        const val NAME = "acme/payments"
        const val WORK_ITEM = "chorus://task/01JABC"
        const val OTHER_SHA = "f00dfeed"
        const val COMMITTED_AT = "2026-09-13T10:00:00Z"
        const val INGEST = "/api/v1/ingest/deployment"
        const val INGEST_TOKEN = "test-ingest-token" // not-a-secret: application-test.yml's fixture
        const val SUBSCRIPTIONS = "/api/v1/subscriptions"
        const val SUBSCRIBER = "lifecycle-ops"
        const val OK = 200
        const val CREATED = 201
        const val ACCEPTED = 202
        val SUCCESSFUL = 200..201
        val BASE: Instant = Instant.parse("2026-09-13T11:00:00Z")
        val STATUSES = mapOf("succeeded" to "SUCCESS", "failed" to "FAILED")
        val SHA256 = Regex("^[0-9a-f]{64}$")
        val DERIVED: Duration = Duration.ofSeconds(15)
        val QUIET: Duration = Duration.ofSeconds(2)
    }
}
