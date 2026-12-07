package com.repodatagraph.application.contextpack

import com.repodatagraph.domain.model.BudgetUsed
import com.repodatagraph.domain.model.CitedEdge
import com.repodatagraph.domain.model.CitedNode
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackEdge
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.PackStub
import com.repodatagraph.domain.port.out.PackRenderer
import com.repodatagraph.domain.port.out.TokenEstimator

/**
 * Fills a pack to its budget (#79, FR4; docs/adr/0022).
 *
 * Nodes are taken in rank order, each with the edges between it and the nodes already in the pack,
 * and each is measured as the renderer writes it. A node whose text would not fit what is left is
 * skipped, and later, smaller ones may still fit: first fit over the ranked list, not stop at the
 * first that overflows. What the header and the "not included" footer cost is set aside first. With
 * `include.stubs`, an edge from a node in the pack to one left out is then added where it fits.
 *
 * The body is then written whole and measured, because a header that states what the pack used, and
 * edge ids numbered in the order they are written, can each move the count a little: the numbers
 * are written again until they agree with the body they are in, and while the body is over budget
 * the last node taken is put back. So a pack is never over its budget, unless its header alone is.
 */
internal class Packer(
    private val renderer: PackRenderer,
    private val estimator: TokenEstimator,
    private val budget: PackBudget,
    private val include: PackInclude,
    private val contents: (Packed, BudgetUsed) -> PackContents,
) {
    /** What the pack holds, in the order it is written, and what the budget left out, most relevant first. */
    data class Packed(
        val nodes: List<CitedNode>,
        val edges: List<CitedEdge>,
        val stubs: List<PackStub>,
        val overBudget: List<PackNode>,
    )

    /** The pack as written, and what it used. */
    data class Result(
        val contents: PackContents,
        val body: String,
        val used: BudgetUsed,
    )

    private data class Size(
        val tokens: Int,
        val bytes: Int,
    ) {
        operator fun plus(other: Size) = Size(tokens + other.tokens, bytes + other.bytes)
    }

    /**
     * [ranked] in the order they should be taken, [edges] every edge among the candidates, and
     * [leftOut] the nodes a stub may still name though they are not candidates (those below the
     * confidence asked for).
     */
    fun pack(
        ranked: List<PackNode>,
        edges: List<PackEdge>,
        leftOut: List<PackNode> = emptyList(),
    ): Result {
        val touching =
            edges
                .sortedBy { it.id }
                .flatMap { listOf(it.edge.from.id to it, it.edge.to.id to it) }
                .groupBy({ it.first }, { it.second })
        val taken = linkedMapOf<String, CitedNode>()
        val skipped = mutableListOf<PackNode>()
        val reserved = measure(renderer.render(contents(Packed(emptyList(), emptyList(), emptyList(), ranked), BudgetUsed(0, 0, 0))))
        var spent = reserved
        var edgeCount = 0
        ranked.forEach { node ->
            val cited = CitedNode("n${taken.size + 1}", node)
            val joined =
                touching[node.node.id].orEmpty().mapNotNull { edge ->
                    val from = if (edge.edge.from.id == node.node.id) cited else taken[edge.edge.from.id]
                    val to = if (edge.edge.to.id == node.node.id) cited else taken[edge.edge.to.id]
                    if (from == null || to == null) null else CitedEdge("e${edgeCount + 1}", edge, from, to).also { edgeCount++ }
                }
            val cost = joined.fold(measure(renderer.node(cited, include))) { size, edge -> size + measure(renderer.edge(edge, include)) }
            if (fits(spent + cost, counted(taken.values) + if (node.anchor) 0 else 1)) {
                taken[node.node.id] = cited
                spent += cost
            } else {
                edgeCount -= joined.size
                skipped += node
            }
        }
        var packed = numbered(taken.values.toList(), edges, emptyList(), skipped)
        if (include.stubs) packed = withStubs(packed, edges, leftOut, spent)
        return written(packed)
    }

    /** The stubs that fit what is left, the most relevant far node first. */
    private fun withStubs(
        packed: Packed,
        edges: List<PackEdge>,
        leftOut: List<PackNode>,
        spentBefore: Size,
    ): Packed {
        var spent = spentBefore
        val inPack = packed.nodes.associateBy { it.id }
        val outside = (packed.overBudget + leftOut).associateBy { it.node.id }
        val candidates =
            edges
                .mapNotNull { edge ->
                    val from = edge.edge.from.id
                    val to = edge.edge.to.id
                    when {
                        from in inPack && to in outside -> PackStub("", edge, inPack.getValue(from), outside.getValue(to), outgoing = true)
                        to in inPack && from in outside -> PackStub("", edge, inPack.getValue(to), outside.getValue(from), outgoing = false)
                        else -> null
                    }
                }.sortedWith(compareByDescending<PackStub> { it.far.relevance }.thenBy { it.edge.id })
        val kept = mutableListOf<PackStub>()
        candidates.forEachIndexed { index, stub ->
            val cost = measure(renderer.stub(stub.copy(cite = "e${packed.edges.size + index + 1}"), include))
            if (fits(spent + cost, counted(packed.nodes))) {
                kept += stub
                spent += cost
            }
        }
        return numbered(packed.nodes, packed.edges.map { it.edge }, kept, packed.overBudget)
    }

    /**
     * Writes the body until the use it states is the use it has, and puts back the last node taken
     * while it is over budget.
     */
    private fun written(first: Packed): Result {
        var packed = first
        while (true) {
            val nodes = counted(packed.nodes)
            var used = BudgetUsed(nodes, 0, 0)
            var body = ""
            var rewrites = 0
            while (rewrites++ < MAX_REWRITES) {
                body = renderer.render(contents(packed, used))
                val size = measure(body)
                val measured = BudgetUsed(nodes, size.tokens, size.bytes)
                if (measured == used) break
                used = measured
            }
            val size = measure(body)
            val actual = BudgetUsed(nodes, size.tokens, size.bytes)
            if (fits(size, nodes) || packed.nodes.isEmpty()) return Result(contents(packed, actual), body, actual)
            packed = withoutLast(packed)
        }
    }

    private fun withoutLast(packed: Packed): Packed {
        val last = packed.nodes.last()
        val nodes = packed.nodes.dropLast(1)
        val edges = packed.edges.filter { it.from.id != last.id && it.to.id != last.id }.map { it.edge }
        val stubs = packed.stubs.filter { it.near.id != last.id }
        return numbered(nodes, edges, stubs, packed.overBudget + last.node)
    }

    /**
     * The pack with its ids as it is written: nodes `n1`... in order, then under each node the edges
     * it leaves, by the node they reach, and its stubs, each numbered `e1`... in that order.
     */
    private fun numbered(
        nodes: List<CitedNode>,
        edges: List<PackEdge>,
        stubs: List<PackStub>,
        overBudget: List<PackNode>,
    ): Packed {
        val renumbered = nodes.mapIndexed { index, node -> CitedNode("n${index + 1}", node.node) }
        val byId = renumbered.associateBy { it.id }
        val position = renumbered.withIndex().associate { (index, node) -> node.id to index }
        val leaving =
            edges
                .filter { it.edge.from.id in byId && it.edge.to.id in byId }
                .distinctBy { it.id }
                .groupBy { it.edge.from.id }
        val stubsAt = stubs.groupBy { it.near.id }
        val citedEdges = mutableListOf<CitedEdge>()
        val citedStubs = mutableListOf<PackStub>()
        var next = 1
        renumbered.forEach { node ->
            leaving[node.id]
                .orEmpty()
                .sortedWith(compareBy<PackEdge> { position.getValue(it.edge.to.id) }.thenBy { it.edge.type })
                .forEach { citedEdges += CitedEdge("e${next++}", it, node, byId.getValue(it.edge.to.id)) }
            stubsAt[node.id]
                .orEmpty()
                .sortedWith(compareByDescending<PackStub> { it.far.relevance }.thenBy { it.edge.id })
                .forEach { citedStubs += it.copy(cite = "e${next++}", near = node) }
        }
        return Packed(renumbered, citedEdges, citedStubs, overBudget.sortedWith(Relevance.LEFT_OUT))
    }

    private fun fits(
        size: Size,
        nodes: Int,
    ): Boolean =
        (budget.maxTokens == null || size.tokens <= budget.maxTokens) &&
            (budget.maxBytes == null || size.bytes <= budget.maxBytes) &&
            (budget.maxNodes == null || nodes <= budget.maxNodes)

    /** The nodes a budget of nodes counts: those beside the anchors, as #96 counts them beside its start. */
    private fun counted(nodes: Collection<CitedNode>): Int = nodes.count { !it.node.anchor }

    private fun measure(text: String): Size = Size(estimator.estimate(text), text.toByteArray(Charsets.UTF_8).size)

    private companion object {
        /** Enough for the stated use to settle: a count gains a digit at most once or twice. */
        const val MAX_REWRITES = 4
    }
}
