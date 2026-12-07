package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.acceptance.support.AgentWorld
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.McpWorld
import com.repodatagraph.acceptance.support.dig
import com.repodatagraph.adapter.out.tokens.HeuristicTokenEstimator
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.GraphStore
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import io.modelcontextprotocol.spec.McpSchema
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.http.HttpMethod
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

/**
 * Context packs for prompts (#79): `POST /api/v1/context-pack` asked for anchors, a budget in
 * tokens or bytes and a rendering, and the MCP `context_pack` tool that answers its Markdown. The
 * graph is seeded through [GraphStore] with the confidence, inference and validity each step states,
 * and the requests are made as the agent the background registers, whose role clears it for
 * `internal` and nothing above.
 */
class ContextPackRenderSteps(
    private val world: ApiWorld,
    private val agents: AgentWorld,
    private val mcp: McpWorld,
    private val graphStore: GraphStore,
    private val neo4jClient: Neo4jClient,
    private val objectMapper: ObjectMapper,
) {
    private val bodies = mutableListOf<String>()
    private val manifests = mutableListOf<JsonNode>()

    @Given("the pack graph has Repository {string} OWNED_BY Team {string} at confidence {double}, observed {string}")
    fun repositoryOwnedByTeam(
        repository: String,
        team: String,
        confidence: Double,
        observed: String,
    ) {
        val at = Instant.parse(observed)
        val teamKey = NodeKey("Team", team)
        graphStore.upsertNode(GraphNode(teamKey, mapOf("name" to team, "email" to "$team@acme.example"), stated(1.0, observedAt = at)))
        graphStore.upsertEdge(GraphEdge("OWNED_BY", repository(repository), teamKey, emptyMap(), stated(confidence, observedAt = at)))
    }

    @Given("the pack graph has Repository {string} DEPENDS_ON Repository {string} as a library at confidence {double}, inferred")
    fun repositoryDependsOnInferred(
        from: String,
        to: String,
        confidence: Double,
    ) {
        graphStore.upsertEdge(
            GraphEdge(
                "DEPENDS_ON",
                repository(from),
                repository(to),
                mapOf("kind" to "library", "manifest" to "build.gradle.kts"),
                stated(confidence, inferred = true),
            ),
        )
    }

    @Given("the pack graph has Repository {string} DEPENDS_ON Repository {string} as a library at confidence {double}")
    fun repositoryDependsOn(
        from: String,
        to: String,
        confidence: Double,
    ) {
        graphStore.upsertEdge(GraphEdge("DEPENDS_ON", repository(from), repository(to), mapOf("kind" to "library"), stated(confidence)))
    }

    @Given("the pack graph has Repository {string} OWNS_RESOURCE CloudResource {string} at confidence {double}, inferred")
    fun repositoryOwnsResource(
        repository: String,
        resource: String,
        confidence: Double,
    ) {
        val key = NodeKey("CloudResource", resource)
        val props =
            mapOf(
                "provider" to resource.substringBefore(':'),
                "resourceId" to resource.substringAfter(':'),
                "resourceType" to "rds",
                "name" to resource.substringAfterLast(':'),
            )
        graphStore.upsertNode(GraphNode(key, props, stated(1.0)))
        graphStore.upsertEdge(
            GraphEdge("OWNS_RESOURCE", repository(repository), key, mapOf("rule" to "tag"), stated(confidence, inferred = true)),
        )
    }

    /**
     * A relationship the registry does not declare, written straight into Neo4j as an older
     * integration might have left it: the walk follows any relationship, so the restricted node it
     * reaches is a candidate the policy must take out before anything is ranked.
     */
    @Given("the restricted ServicePrincipal {string} is linked to Repository {string}")
    fun theRestrictedServicePrincipalIsLinked(
        principal: String,
        repository: String,
    ) {
        val repositoryKey = repository(repository)
        neo4jClient
            .query(
                """
                MATCH (s:ServicePrincipal { key: ${'$'}principal }), (r:Repository { key: ${'$'}repository })
                MERGE (s)-[d:DEPLOYS]->(r)
                SET d.prov_sourceSystem = 'manual', d.prov_confidence = 1.0, d.prov_inferred = false,
                    d.prov_ingestedAt = ${'$'}at, d.prov_validFrom = ${'$'}at
                """.trimIndent(),
            ).bindAll(mapOf("principal" to principal, "repository" to repositoryKey.key, "at" to SEEDED_AT.atZone(ZoneOffset.UTC)))
            .run()
        val linked =
            neo4jClient
                .query("MATCH (:ServicePrincipal { key: \$principal })-[:DEPLOYS]->(:Repository) RETURN count(*) AS n")
                .bindAll(mapOf("principal" to principal))
                .fetchAs(Long::class.javaObjectType)
                .one()
                .orElse(0L)
        assertEquals(1L, linked, "the ServicePrincipal $principal was not linked to $repository")
    }

    @Given("the pack graph's DEPENDS_ON edge from {string} to {string} was retired at {string}")
    fun theDependsOnEdgeWasRetired(
        from: String,
        to: String,
        at: String,
    ) {
        val existing = checkNotNull(graphStore.findEdge("DEPENDS_ON", repository(from), repository(to))) { "no edge $from -> $to" }
        graphStore.upsertEdge(existing.copy(provenance = existing.provenance.copy(validTo = Instant.parse(at))))
    }

    @When("copilot requests a context pack:")
    fun copilotRequestsAContextPack(body: String) {
        request(body)
    }

    @When("copilot requests the same context pack twice:")
    fun copilotRequestsTheSamePackTwice(body: String) {
        bodies.clear()
        manifests.clear()
        repeat(2) {
            request(body)
            assertEquals(200, world.lastStatus(), world.lastResponse().body)
            bodies += world.lastResponse().body.orEmpty()
            manifests.add(manifest())
        }
    }

    @When("the agent {string} calls the MCP tool {string} with:")
    fun theAgentCallsTheMcpTool(
        agent: String,
        tool: String,
        arguments: String,
    ) {
        mcp.call(tool, arguments, agents.authorization(agent))
    }

    @Then("the pack's content type is {string}")
    fun thePacksContentTypeIs(type: String) {
        val contentType = world.lastResponse().headers.contentType
        assertEquals(type, "${contentType?.type}/${contentType?.subtype}")
    }

    @Then("the pack's estimated tokens are at most {int}")
    fun thePacksEstimatedTokensAreAtMost(tokens: Int) {
        val body = world.lastResponse().body.orEmpty()
        val estimated = HeuristicTokenEstimator().estimate(body)
        assertTrue(estimated <= tokens, "the pack is $estimated tokens:\n$body")
        assertEquals(estimated, manifest().dig("budget.used.tokens").asInt(), "the manifest's count is not the body's")
    }

    @Then("the manifest includes fewer nodes than it had candidates")
    fun theManifestIncludesFewerNodesThanCandidates() {
        val manifest = manifest()
        val included = manifest.dig("included.nodes").asInt()
        val candidates = manifest.path("candidates").asInt()
        assertTrue(included in 1 until candidates, "included $included of $candidates: $manifest")
    }

    @Then("the manifest's excluded.overBudget is not empty")
    fun theOverBudgetListIsNotEmpty() {
        val overBudget = manifest().dig("excluded.overBudget")
        assertTrue(overBudget.isArray && overBudget.size() > 0, manifest().toString())
        overBudget.forEach { assertTrue(it.path("nodeId").isTextual && it.path("score").isNumber, it.toString()) }
    }

    @Then("the manifest's excluded.{word} is {int}")
    fun theManifestsExcludedCountIs(
        field: String,
        count: Int,
    ) {
        assertEquals(count, manifest().dig("excluded.$field").asInt(), manifest().toString())
    }

    @Then("the pack's first node heading is {string}")
    fun thePacksFirstNodeHeadingIs(heading: String) {
        val lines =
            world
                .lastResponse()
                .body
                .orEmpty()
                .lines()
        assertTrue(lines.first().startsWith("# Context pack ("), lines.first())
        assertEquals(heading, lines.first { it.startsWith("## ") })
    }

    @Then("{string} appears in the pack before {string}")
    fun appearsInThePackBefore(
        first: String,
        second: String,
    ) {
        val body = world.lastResponse().body.orEmpty()
        val at = body.indexOf(first)
        assertTrue(at >= 0, "no '$first' in:\n$body")
        assertTrue(body.indexOf(second) > at, "'$second' is not after '$first' in:\n$body")
    }

    @Then("the pack's line for the DEPENDS_ON edge to {string} contains {string}")
    fun thePacksLineForTheEdgeContains(
        target: String,
        text: String,
    ) {
        val body = world.lastResponse().body.orEmpty()
        val line =
            body.lines().firstOrNull { "DEPENDS_ON" in it && "Repository $target" in it } ?: error("no edge line to $target in:\n$body")
        assertTrue(text in line, line)
    }

    @Then("the manifest cites {string} as {string}")
    fun theManifestCites(
        cite: String,
        id: String,
    ) {
        assertEquals(
            id,
            manifest()
                .path("citations")
                .path(cite)
                .path("id")
                .asText(),
            manifest().toString(),
        )
    }

    @Then("the pack does not contain {string}")
    fun thePackDoesNotContain(text: String) {
        val body = world.lastResponse().body.orEmpty()
        assertFalse(text in body, body)
    }

    @Then("the pack contains {string}")
    fun thePackContains(text: String) {
        val body = world.lastResponse().body.orEmpty()
        assertTrue(text in body, body)
    }

    @Then("the two packs are byte-identical and their manifests' packHash values are equal")
    fun theTwoPacksAreByteIdentical() {
        assertEquals(2, bodies.size)
        assertEquals(bodies[0], bodies[1])
        val hashes = manifests.map { it.path("packHash").asText() }
        assertTrue(hashes[0].matches(Regex("^[0-9a-f]{64}$")), hashes[0])
        assertEquals(hashes[0], hashes[1])
    }

    @Then("the pack's @context defines every edge type its @graph uses")
    fun theContextDefinesEveryEdgeType() {
        val pack = world.lastBody()
        val context = pack.path("@context")
        val used =
            pack
                .path("@graph")
                .flatMap { node ->
                    node
                        .fieldNames()
                        .asSequence()
                        .filter { EDGE_NAME.matches(it) }
                        .toList()
                }.toSet()
        assertTrue(used.isNotEmpty(), "no edge in $pack")
        used.forEach { edge ->
            assertEquals("@id", context.path(edge).path("@type").asText(), "$edge is not a link in $context")
        }
    }

    @Then("the pack's @graph contains {string}")
    fun theGraphContains(id: String) {
        val ids = world.lastBody().path("@graph").map { it.path("@id").asText() }
        assertTrue(id in ids, "$id not in $ids")
    }

    @Then("the context document defines the edge type {string} as a link")
    fun theContextDocumentDefinesTheEdgeType(edge: String) {
        val context = world.lastBody().path("@context")
        assertEquals("@id", context.path(edge).path("@type").asText(), context.toString())
        assertEquals("sdlc:$edge", context.path(edge).path("@id").asText(), context.toString())
    }

    @Then("the JSON pack's node {string} is cited as {string}")
    fun theJsonPacksNodeIsCited(
        id: String,
        cite: String,
    ) {
        val node = world.lastBody().path("nodes").firstOrNull { it.path("id").asText() == id } ?: error("$id not in ${world.lastBody()}")
        assertEquals(cite, node.path("cite").asText(), node.toString())
    }

    @Then("the JSON pack's inline manifest cites {string} as {string}")
    fun theJsonPacksInlineManifestCites(
        cite: String,
        id: String,
    ) {
        val manifest = world.lastBody().path("manifest")
        assertEquals(
            id,
            manifest
                .path("citations")
                .path(cite)
                .path("id")
                .asText(),
            manifest.toString(),
        )
        assertTrue(manifest.path("generatedAt").isMissingNode, "the body carries a timestamp: $manifest")
    }

    @Then("the refused field is {string}")
    fun theRefusedFieldIs(field: String) {
        assertEquals(field, world.lastBody().path("field").asText(), world.lastResponse().body)
    }

    @Then("the missing anchors are {string}")
    fun theMissingAnchorsAre(ids: String) {
        assertEquals(ids.split(",").map(String::trim), world.lastBody().path("missing").map { it.asText() }, world.lastResponse().body)
    }

    @Then("the tool's first content is Markdown starting {string}")
    fun theToolsFirstContentIsMarkdown(prefix: String) {
        val texts = texts()
        assertTrue(texts.first().startsWith(prefix), texts.first())
    }

    @Then("the tool's second content is the manifest, citing {string}")
    fun theToolsSecondContentIsTheManifest(id: String) {
        val texts = texts()
        assertEquals(2, texts.size, texts.toString())
        val manifest = objectMapper.readTree(texts[1])
        val cited = manifest.path("citations").map { it.path("id").asText() }
        assertTrue(id in cited, "$id not cited in $manifest")
        assertTrue(manifest.path("packHash").isTextual, manifest.toString())
    }

    @Then("the tool result field {string} contains {string}")
    fun theToolResultFieldContains(
        path: String,
        text: String,
    ) {
        val value = mcp.lastStructured().dig(path).asText()
        assertTrue(text in value, mcp.lastText())
    }

    private fun texts(): List<String> =
        mcp
            .lastResult()
            .content()
            .filterIsInstance<McpSchema.TextContent>()
            .map { it.text() }

    private fun request(body: String) {
        world.exchangeAs(agents.authorization(AGENT), HttpMethod.POST, PATH, objectMapper.readValue(body, Map::class.java))
    }

    /** The manifest of the last pack: its header, which every format carries. */
    private fun manifest(): JsonNode {
        val header = world.lastHeader(MANIFEST_HEADER) ?: error("no $MANIFEST_HEADER on ${world.lastResponse()}")
        return objectMapper.readTree(Base64.getDecoder().decode(header))
    }

    private fun repository(key: String): NodeKey {
        val node = NodeKey("Repository", key)
        if (graphStore.findNode(node) == null) {
            val (host, org, name) = key.split('/')
            val props =
                mapOf(
                    "url" to "https://$key",
                    "host" to host,
                    "org" to org,
                    "name" to name,
                    "defaultBranch" to "main",
                    "topics" to emptyList<String>(),
                    "codeowners" to emptyList<String>(),
                )
            graphStore.upsertNode(GraphNode(node, props, stated(1.0)))
        }
        return node
    }

    private fun stated(
        confidence: Double,
        inferred: Boolean = false,
        observedAt: Instant? = null,
    ): Provenance =
        Provenance(
            sourceSystem = "github",
            ingestedAt = SEEDED_AT,
            observedAt = observedAt ?: SEEDED_AT,
            validFrom = SEEDED_AT,
            confidence = confidence,
            inferred = inferred,
        )

    private companion object {
        const val AGENT = "copilot"
        const val PATH = "/api/v1/context-pack"
        const val MANIFEST_HEADER = "X-Sdlc-Context-Manifest"
        val EDGE_NAME = Regex("^[A-Z][A-Z_]+$")
        val SEEDED_AT: Instant = Instant.parse("2026-09-01T09:00:00Z")
    }
}
