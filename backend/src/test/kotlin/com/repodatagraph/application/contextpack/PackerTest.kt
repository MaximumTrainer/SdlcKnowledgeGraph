package com.repodatagraph.application.contextpack

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.adapter.out.render.MarkdownRenderer
import com.repodatagraph.adapter.out.tokens.HeuristicTokenEstimator
import com.repodatagraph.domain.model.BudgetUsed
import com.repodatagraph.domain.model.CitedNode
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackEdge
import com.repodatagraph.domain.model.PackExclusions
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackManifest
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.ProvenanceSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.core.io.DefaultResourceLoader
import java.time.Instant

/**
 * Packing to a budget (#79, FR4): nodes taken in rank order, each with the edges to the nodes before
 * it, a node that would not fit skipped while later, smaller ones may still fit; the edges and stubs
 * numbered in the order they are written; and the body, as written, never over its budget.
 */
class PackerTest {
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val renderer = MarkdownRenderer(registry)
    private val estimator = HeuristicTokenEstimator()
    private val seen = Instant.parse("2026-09-01T00:00:00Z")
    private val provenance = Provenance("github", ingestedAt = seen, observedAt = seen, validFrom = seen)

    private fun node(
        id: String,
        relevance: Double,
        anchor: Boolean = false,
        props: Map<String, Any?> = mapOf("name" to id.substringAfter(':')),
    ) = PackNode(
        node = GraphNode(NodeKey.parse(id), props, provenance),
        label = id,
        distance = if (anchor) 0 else 1,
        confidence = 1.0,
        inferred = false,
        score = 0.0,
        tier = EnvironmentTier.OTHER,
        via = emptyList(),
        provenance = ProvenanceSummary("github", seen, 1.0, inferred = false, stale = false),
        relevance = relevance,
        anchor = anchor,
    )

    private fun edge(
        type: String,
        from: PackNode,
        to: PackNode,
    ) = PackEdge(
        GraphEdge(type, from.node.key, to.node.key, emptyMap(), provenance),
        "",
        ProvenanceSummary("github", seen, 1.0, inferred = false, stale = false),
    )

    private val anchor = node("Repository:github.com/acme/payments", 1.0, anchor = true)
    private val team = node("Team:payments-team", 0.8)
    private val big = node("Service:big", 0.7, props = mapOf("name" to "big", "description" to "x".repeat(110)))
    private val small = node("Team:small", 0.6)
    private val ranked = listOf(anchor, team, big, small)
    private val edges =
        listOf(
            edge("OWNED_BY", anchor, team),
            edge("DEPENDS_ON", big, anchor),
            edge("OWNED_BY", big, small),
            edge("DEPENDS_ON", anchor, small),
        )

    private fun packer(
        budget: PackBudget,
        include: PackInclude = PackInclude(),
    ): Packer {
        val request = PackRequest(PackSelection.Anchors(listOf(anchor.node.id)), budget, include = include, format = PackFormat.MARKDOWN)
        return Packer(renderer, estimator, budget, include) { packed, used ->
            PackContents(
                request = request,
                template = null,
                reached = ranked.size - 1,
                truncated = packed.overBudget.isNotEmpty(),
                cut = packed.overBudget.size,
                nodes = packed.nodes,
                edges = packed.edges,
                stubs = packed.stubs,
                manifest =
                    PackManifest(
                        candidates = ranked.size - 1,
                        includedNodes = packed.nodes.size,
                        includedEdges = packed.edges.size,
                        includedStubs = packed.stubs.size,
                        excluded = PackExclusions(0, 0, emptyList(), packed.overBudget.size, false),
                        requested = budget,
                        used = used,
                        estimator = estimator.name,
                        asOf = null,
                        policyRevision = null,
                        citations = emptyMap(),
                    ),
            )
        }
    }

    @Test
    fun `with room for everything, every node and every edge between them is packed, in rank order`() {
        val result = packer(PackBudget(maxTokens = 2000)).pack(ranked, edges)

        assertEquals(listOf("n1", "n2", "n3", "n4"), result.contents.nodes.map { it.cite })
        assertEquals(ranked.map { it.node.id }, result.contents.nodes.map { it.id })
        assertEquals(4, result.contents.edges.size)
        assertEquals(BudgetUsed(3, estimator.estimate(result.body), result.body.toByteArray().size), result.used)
    }

    @Test
    fun `a node that does not fit is skipped, and a later, smaller one still goes in`() {
        val all = packer(PackBudget(maxTokens = 2000)).pack(ranked, edges).used.tokens
        val bigCost = estimator.estimate(renderer.node(CitedNode("n3", big), PackInclude()))

        val result = packer(PackBudget(maxTokens = all - bigCost)).pack(ranked, edges)

        val packed = result.contents.nodes.map { it.id }
        assertEquals(listOf(anchor, team, small).map { it.node.id }, packed, "first fit, not stop at the first that overflows")
        assertEquals(1, result.contents.cut)
    }

    @Test
    fun `an edge is written under the node it leaves, and edges are numbered in the order they are written`() {
        val result = packer(PackBudget(maxTokens = 2000)).pack(ranked, edges)

        val cites = Regex("""\[(e\d+)]""").findAll(result.body).map { it.groupValues[1] }.toList()
        assertEquals((1..cites.size).map { "e$it" }, cites)
        result.contents.edges.forEach { edge ->
            val under = result.body.substringBefore("[${edge.cite}]").substringAfterLast("## [")
            assertTrue(under.startsWith(edge.from.cite + "]"), "${edge.cite} is under ${edge.from.cite}")
        }
    }

    @Test
    fun `a node budget counts the nodes beside the anchors`() {
        val result = packer(PackBudget(maxNodes = 1)).pack(ranked, edges)

        assertEquals(listOf(anchor.node.id, team.node.id), result.contents.nodes.map { it.id })
        assertEquals(2, result.contents.cut)
        assertEquals(BudgetUsed(1, result.used.tokens, result.used.bytes), result.used)
    }

    @Test
    fun `with stubs, an edge to a node left out names it where there is room`() {
        val result = packer(PackBudget(maxNodes = 1), PackInclude(stubs = true)).pack(ranked, edges, leftOut = emptyList())

        val stubs = result.contents.stubs
        assertEquals(setOf("Service:big", "Team:small"), stubs.map { it.far.node.id }.toSet())
        assertTrue(stubs.all { it.near.id == anchor.node.id })
        assertTrue("[not included, score 0.70]" in result.body, result.body)
    }

    @ParameterizedTest(name = "{0} tokens")
    @ValueSource(ints = [60, 80, 100, 120, 150, 180, 220, 260, 300, 400])
    fun `the body as written is never over a token budget, whatever the budget`(budget: Int) {
        val result = packer(PackBudget(maxTokens = budget), PackInclude(stubs = true)).pack(ranked, edges)

        assertTrue(estimator.estimate(result.body) <= budget || result.contents.nodes.isEmpty(), "${result.used.tokens} > $budget")
        assertEquals(estimator.estimate(result.body), result.used.tokens, "the header states what the body uses")
        assertTrue(PackText(result.body).header.contains("${result.used.tokens}/"), result.body.lineSequence().first())
    }

    @ParameterizedTest(name = "{0} bytes")
    @ValueSource(ints = [200, 400, 700, 1000, 2000])
    fun `the body as written is never over a byte budget`(budget: Int) {
        val result = packer(PackBudget(maxBytes = budget)).pack(ranked, edges)

        assertTrue(result.body.toByteArray().size <= budget || result.contents.nodes.isEmpty(), "${result.used.bytes} > $budget")
    }

    private class PackText(
        body: String,
    ) {
        val header: String = body.lineSequence().first().replace(" ", "")
    }
}
