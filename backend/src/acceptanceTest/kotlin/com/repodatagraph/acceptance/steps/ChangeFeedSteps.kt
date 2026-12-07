package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.ChangeStreamClient
import com.repodatagraph.acceptance.support.FakeReceiver
import com.repodatagraph.acceptance.support.McpWorld
import io.cucumber.java.After
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.core.env.Environment
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.http.HttpMethod
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The graph change feed (#76): writes made through the API as the suite's principal, the feed read
 * as the agent `copilot` and as users with roles of their own, the stream followed by a real
 * Server-Sent Events client, and webhooks delivered to [FakeReceiver].
 *
 * Two fixtures reach under the API, each where the API has no way to reach that state on demand: the
 * log emptied after the Background, so a scenario counts its sequences from 1 as the issue writes
 * them, and the log's bookkeeping set as if the archive had already trimmed it.
 */
class ChangeFeedSteps(
    private val world: ApiWorld,
    private val agents: AgentWorld,
    private val mcp: McpWorld,
    private val neo4jClient: Neo4jClient,
    private val environment: Environment,
    private val objectMapper: ObjectMapper,
) {
    private val users = mutableMapOf<String, String>()
    private var stream: ChangeStreamClient? = null
    private var subscription: JsonNode? = null
    private var deliveredSequence: Long? = null

    @After
    fun closeTheStream() {
        stream?.close()
    }

    @Given("a user {string} with role {string}")
    fun aUserWithRole(
        name: String,
        role: String,
    ) {
        users[name] = agents.user(name, scopesFor(role), role).also { agents.rememberUser(name, it) }
    }

    @Given("the change log is empty")
    fun theChangeLogIsEmpty() {
        neo4jClient.query("MATCH (e:ChangeEvent) DETACH DELETE e").run()
        neo4jClient.query("MATCH (c:ChangeFeed) DETACH DELETE c").run()
        FakeReceiver.reset()
    }

    @Given("Repository {string} is created")
    fun repositoryIsCreated(key: String) {
        world.post("/api/v1/nodes/Repository", mapOf("props" to repository(key)))
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
    }

    @Given("Team {string} is created")
    fun teamIsCreated(name: String) {
        world.post("/api/v1/nodes/Team", mapOf("props" to mapOf("name" to name)))
        assertEquals(201, world.lastStatus(), world.lastResponse().body)
    }

    @Given("^Teams (.+) were created$")
    fun teamsWereCreated(names: String) {
        QUOTED.findAll(names).map { it.groupValues[1] }.forEach(::teamIsCreated)
    }

    @When("an OWNED_BY edge is stated from Repository {string} to Team {string}")
    fun anOwnedByEdgeIsStated(
        repository: String,
        team: String,
    ) {
        world.post("/api/v1/edges", mapOf("type" to "OWNED_BY", "fromId" to "Repository:$repository", "toId" to "Team:$team"))
        assertTrue(world.lastStatus() in 200..299, world.lastResponse().body)
    }

    @When("the description of Repository {string} is updated to {string}")
    fun theDescriptionIsUpdated(
        key: String,
        description: String,
    ) {
        world.put("/api/v1/nodes/Repository/$key", mapOf("props" to repository(key) + ("description" to description)))
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
    }

    @When("Team {string} is retired")
    fun teamIsRetired(name: String) {
        val retire = mapOf("props" to mapOf("name" to name), "provenance" to mapOf("validTo" to Instant.now().toString()))
        world.put("/api/v1/nodes/Team/$name", retire)
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
    }

    @When("Team {string} is stated as current again")
    fun teamIsCurrentAgain(name: String) {
        world.put("/api/v1/nodes/Team/$name", mapOf("props" to mapOf("name" to name)))
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
    }

    @When("Team {string} is deleted")
    fun teamIsDeleted(name: String) {
        world.delete("/api/v1/nodes/Team/$name")
        assertTrue(world.lastStatus() in 200..299, world.lastResponse().body)
    }

    @Then("GET \\/api\\/v1\\/changes returns {int} events with strictly increasing sequence")
    fun getChangesReturns(count: Int) {
        world.get("/api/v1/changes")
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val sequences = items().map { it.path("sequence").asLong() }
        assertEquals(count, sequences.size, world.lastResponse().body)
        assertEquals(sequences.sorted().distinct(), sequences, "not strictly increasing: $sequences")
    }

    @Given("the latest sequence is {int}")
    fun theLatestSequenceIs(sequence: Int) {
        val head = objectMapper.readTree(world.peek("/api/v1/changes").body)
        assertEquals(sequence.toLong(), head.path("latestSequence").asLong(), head.toString())
    }

    @When("copilot GETs {string}")
    fun copilotGets(path: String) {
        world.exchangeAs(agents.authorization(COPILOT), HttpMethod.GET, path)
    }

    @When("{string} with role {string} GETs {string}")
    fun aUserWithRoleGets(
        name: String,
        role: String,
        path: String,
    ) {
        world.exchangeAs(agents.user(name, scopesFor(role), role), HttpMethod.GET, path)
    }

    @Then("event {int} has op {string}, edge type {string} and changedProperties {string}")
    fun eventHasOpAndEdge(
        sequence: Int,
        op: String,
        edgeType: String,
        changed: String,
    ) {
        val event = event(sequence)
        assertEquals(op, event.path("op").asText(), event.toString())
        assertEquals(edgeType, event.path("edge").path("type").asText(), event.toString())
        assertEquals(list(changed), event.path("changedProperties").map { it.asText() }, event.toString())
    }

    @Then("event {int} has op {string} and changedProperties {string}")
    fun eventHasOp(
        sequence: Int,
        op: String,
        changed: String,
    ) {
        val event = event(sequence)
        assertEquals(op, event.path("op").asText(), event.toString())
        assertEquals(list(changed), event.path("changedProperties").map { it.asText() }, event.toString())
    }

    @Then("exactly one event is returned, with targetKey {string}")
    fun exactlyOneEvent(key: String) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertEquals(listOf(key), items().map { it.path("targetKey").asText() })
    }

    @Then("the body does not contain {string}")
    fun theBodyDoesNotContain(text: String) {
        assertFalse(
            world
                .lastResponse()
                .body
                .orEmpty()
                .contains(text),
            world.lastResponse().body,
        )
    }

    @Then("the ops are {string}")
    fun theOpsAre(ops: String) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertEquals(list(ops), items().map { it.path("op").asText() })
    }

    @Then("no event has targetType {string}")
    fun noEventHasTargetType(type: String) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertTrue(items().none { it.path("targetType").asText() == type }, world.lastResponse().body)
    }

    @Then("an event has targetType {string} and targetKey {string}")
    fun anEventHasTarget(
        type: String,
        key: String,
    ) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val found = items().any { it.path("targetType").asText() == type && it.path("targetKey").asText() == key }
        assertTrue(found, world.lastResponse().body)
    }

    @Given("events older than the retention window have been archived and oldestSequence is {int}")
    fun eventsWereArchived(oldest: Int) {
        neo4jClient
            .query(
                """
                MERGE (c:ChangeFeed { key: 'changefeed' })
                SET c.id = 'ChangeFeed:changefeed', c.sequence = ${'$'}latest, c.oldestSequence = ${'$'}oldest
                """.trimIndent(),
            ).bindAll(mapOf("latest" to oldest + ARCHIVED_HEADROOM, "oldest" to oldest.toLong()))
            .run()
    }

    @Given("events {int} and {int} occurred {int} days ago")
    fun eventsOccurredDaysAgo(
        first: Int,
        second: Int,
        days: Int,
    ) {
        neo4jClient
            .query("MATCH (e:ChangeEvent) WHERE e.sequence IN ${'$'}sequences SET e.occurredAt = datetime() - duration({days: ${'$'}days})")
            .bindAll(mapOf("sequences" to listOf(first.toLong(), second.toLong()), "days" to days.toLong()))
            .run()
    }

    @Given("copilot is connected to the change stream from cursor {int} and has received event id {int}")
    fun copilotIsConnected(
        cursor: Int,
        id: Int,
    ) {
        connect(mapOf(), "?cursor=$cursor")
        val event = stream?.nextEvent()
        assertNotNull(event, "no event arrived on the stream")
        assertEquals(id.toString(), event?.id)
    }

    @When("the stream connection drops and copilot reconnects with Last-Event-ID {int}")
    fun copilotReconnects(id: Int) {
        stream?.close()
        connect(mapOf("Last-Event-ID" to id.toString()), "")
    }

    @When("copilot connects to the change stream from cursor {int}")
    fun copilotConnects(cursor: Int) {
        connect(mapOf(), "?cursor=$cursor")
    }

    @Then("copilot receives exactly one event, with id {int} and event {string}")
    fun copilotReceivesOneEvent(
        id: Int,
        name: String,
    ) {
        val client = checkNotNull(stream)
        val event = client.nextEvent()
        assertNotNull(event, "no event arrived on the stream")
        assertEquals(id.toString(), event?.id)
        assertEquals(name, event?.event)
        assertEquals(id.toLong(), objectMapper.readTree(event?.data).path("sequence").asLong())
        assertEquals(null, client.nextEvent(QUIET), "a second event arrived")
    }

    @Then("copilot receives a {string} event naming oldestAvailable {int}, and the stream ends")
    fun copilotReceivesLagged(
        name: String,
        oldest: Int,
    ) {
        val client = checkNotNull(stream)
        val event = client.nextEvent()
        assertNotNull(event, "no event arrived on the stream")
        assertEquals(name, event?.event)
        assertEquals(oldest.toLong(), objectMapper.readTree(event?.data).path("oldestAvailable").asLong())
        assertTrue(client.endsWithin(), "the stream stayed open")
    }

    @Given("ops created a subscription for types {string} to the fake receiver")
    fun opsCreatedASubscription(types: String) {
        val body = mapOf("name" to "ops-hook", "url" to FakeReceiver.url, "filters" to mapOf("types" to list(types)))
        val response = world.exchangeAs(user(OPS), HttpMethod.POST, SUBSCRIPTIONS, body)
        assertEquals(201, response.statusCode.value(), response.body)
        subscription = world.lastBody()
        assertTrue(
            subscription
                ?.path("secret")
                ?.asText()
                .orEmpty()
                .isNotBlank(),
            "no secret was shown",
        )
    }

    @Given("the fake receiver answers {int} to its first request")
    fun theReceiverFailsFirst(status: Int) {
        FakeReceiver.failFirst(status)
    }

    @Given("the fake receiver always answers {int}")
    fun theReceiverAlwaysAnswers(status: Int) {
        FakeReceiver.answer(status)
    }

    @Given("the change feed gives up after {int} attempts")
    fun theFeedGivesUpAfter(attempts: Int) {
        assertEquals(attempts.toString(), environment.getProperty("changefeed.max-attempts"))
    }

    @Then("the receiver eventually receives a POST with a valid X-Sdlc-Signature and one event for {string}")
    fun theReceiverReceives(key: String) {
        val secret = checkNotNull(subscription).path("secret").asText()
        await().atMost(DELIVERY).until { FakeReceiver.answered().any { it.second == 200 } }
        val delivered = FakeReceiver.answered().last { it.second == 200 }.first
        assertEquals("POST", delivered.method.value())
        val body = delivered.bodyAsString
        assertEquals("sha256=" + hmac(secret, body), delivered.getHeader("X-Sdlc-Signature"))
        assertTrue(delivered.getHeader("X-Sdlc-Delivery-Id").orEmpty().isNotBlank(), "no delivery id")
        val events = objectMapper.readTree(body).path("events")
        assertEquals(listOf(key), events.map { it.path("targetKey").asText() })
        assertEquals(subscription?.path("id")?.asText(), objectMapper.readTree(body).path("subscriptionId").asText())
        val sequence = events[0].path("sequence").asLong()
        assertEquals("$sequence-$sequence", delivered.getHeader("X-Sdlc-Sequence-Range"))
        deliveredSequence = sequence
    }

    @Then("the subscription's deliveries list shows one failed and one successful attempt")
    fun theDeliveriesShowAFailureAndASuccess() {
        val deliveries = deliveries()
        assertEquals(listOf("delivered", "failed"), deliveries.map { it.path("status").asText() }, deliveries.toString())
        assertEquals(listOf(200, 500), deliveries.map { it.path("responseCode").asInt() })
    }

    @Then("the subscription's lastDeliveredSequence equals the event's sequence")
    fun theLastDeliveredSequenceIsTheEvents() {
        await().pollInSameThread().atMost(DELIVERY).until { own().path("lastDeliveredSequence").asLong() == deliveredSequence }
    }

    @Then("the subscription is eventually disabled with deadLetteredAt set after {int} attempts")
    fun theSubscriptionIsDeadLettered(attempts: Int) {
        await().pollInSameThread().atMost(DELIVERY).until { own().path("deadLetteredAt").isTextual }
        val dead = own()
        assertEquals(false, dead.path("enabled").asBoolean(), dead.toString())
        assertEquals(attempts, deliveries().count { it.path("status").asText() == "failed" })
        assertEquals(attempts, FakeReceiver.requests().size)
    }

    @When("{string} with role {string} lists the subscriptions")
    fun aUserListsTheSubscriptions(
        name: String,
        role: String,
    ) {
        world.exchangeAs(agents.user(name, scopesFor(role), role), HttpMethod.GET, SUBSCRIPTIONS)
    }

    @When("ops lists the subscriptions")
    fun opsListsTheSubscriptions() {
        world.exchangeAs(user(OPS), HttpMethod.GET, SUBSCRIPTIONS)
    }

    @Then("no subscription is listed")
    fun noSubscriptionIsListed() {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertEquals(0, items().size, world.lastResponse().body)
    }

    @Then("{int} subscription is listed, without its secret")
    fun subscriptionsAreListed(count: Int) {
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertEquals(count, items().size, world.lastResponse().body)
        val secret = checkNotNull(subscription).path("secret").asText()
        assertFalse(
            world
                .lastResponse()
                .body
                .orEmpty()
                .contains(secret),
            "the secret was listed",
        )
        assertTrue(items().none { it.has("secret") })
    }

    @When("copilot POSTs a subscription to the fake receiver")
    fun copilotPostsASubscription() {
        val body = mapOf("name" to "copilot-hook", "url" to FakeReceiver.url, "filters" to mapOf("types" to listOf("Repository")))
        world.exchangeAs(agents.authorization(COPILOT), HttpMethod.POST, SUBSCRIPTIONS, body)
    }

    @When("an MCP client calls {string} as copilot with:")
    fun anMcpClientCallsAsCopilot(
        tool: String,
        arguments: String,
    ) {
        mcp.call(tool, arguments, agents.authorization(COPILOT))
    }

    private fun connect(
        headers: Map<String, String>,
        query: String,
    ) {
        val authorization = mapOf("Authorization" to agents.authorization(COPILOT))
        stream = ChangeStreamClient("${mcp.baseUrl()}/api/v1/changes/stream$query", authorization + headers)
        assertEquals(200, stream?.status(), "the stream was refused")
    }

    private fun own(): JsonNode {
        val id = checkNotNull(subscription).path("id").asText()
        val listed = world.exchangeAs(user(OPS), HttpMethod.GET, SUBSCRIPTIONS)
        assertEquals(200, listed.statusCode.value(), listed.body)
        return objectMapper.readTree(listed.body).path("items").first { it.path("id").asText() == id }
    }

    private fun deliveries(): List<JsonNode> {
        val id = checkNotNull(subscription).path("id").asText()
        val response = world.exchangeAs(user(OPS), HttpMethod.GET, "$SUBSCRIPTIONS/$id/deliveries?limit=10")
        assertEquals(200, response.statusCode.value(), response.body)
        return objectMapper.readTree(response.body).path("items").toList()
    }

    private fun user(name: String): String = checkNotNull(users[name]) { "no user $name in this scenario" }

    private fun items(): List<JsonNode> = world.lastBody().path("items").toList()

    private fun event(sequence: Int): JsonNode =
        items().firstOrNull { it.path("sequence").asInt() == sequence } ?: error("no event $sequence in ${world.lastResponse().body}")

    private fun repository(key: String): Map<String, Any?> =
        mapOf("url" to "https://$key", "defaultBranch" to "main", "topics" to emptyList<String>(), "codeowners" to emptyList<String>())

    private fun list(text: String): List<String> = text.split(",").map(String::trim).filter { it.isNotEmpty() }

    private fun hmac(
        secret: String,
        body: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return mac.doFinal(body.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val COPILOT = "copilot"
        const val OPS = "ops"
        const val SUBSCRIPTIONS = "/api/v1/subscriptions"
        const val ARCHIVED_HEADROOM = 20L
        val QUOTED = Regex("\"([^\"]+)\"")
        val DELIVERY: Duration = Duration.ofSeconds(20)
        val QUIET: Duration = Duration.ofSeconds(2)

        fun scopesFor(role: String): String =
            when (role) {
                "admin" -> "graph:read graph:write graph:admin"
                else -> "graph:read graph:write"
            }
    }
}
