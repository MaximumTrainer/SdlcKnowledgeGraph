package com.repodatagraph.domain.model

import java.time.Instant

/**
 * What a citation id in a pack stands for (#79, FR4): `n1` a node's id, `e1` an edge's id with the
 * triple it is made of, so an agent can quote `[e1]` and a reader can find the fact it means.
 */
data class PackCitation(
    val id: String,
    val from: String? = null,
    val type: String? = null,
    val to: String? = null,
) {
    fun toMap(): Map<String, Any?> {
        val map = linkedMapOf<String, Any?>("id" to id)
        if (type != null) map += listOf("from" to from, "type" to type, "to" to to)
        return map
    }

    companion object {
        fun of(edge: PackEdge) = PackCitation(edge.id, edge.edge.from.id, edge.edge.type, edge.edge.to.id)
    }
}

/** A node the budget left out, with the relevance it lost on (#79, FR4). */
data class OverBudget(
    val nodeId: String,
    val score: Double,
)

/**
 * What a pack left out, and why (#79, FR4): nodes whose best path was less sure than asked, nodes the
 * policy hid from the caller, nodes the budget had no room for (the [overBudget] best of
 * [overBudgetCount]), and whether the walk itself stopped short of every candidate.
 */
data class PackExclusions(
    val belowConfidence: Int,
    val byPolicy: Int,
    val overBudget: List<OverBudget>,
    val overBudgetCount: Int,
    val truncatedCandidates: Boolean,
)

/** How much of its budget a pack used, measured on the body as written, and by which estimator. */
data class BudgetUsed(
    val nodes: Int,
    val tokens: Int,
    val bytes: Int,
)

/**
 * The manifest of a pack (#79, FR4): what it holds and left out, its budget and what it used, the
 * graph state it was read from, and what every citation id stands for.
 *
 * [freshness], [generatedAt] and [packHash] change with the moment rather than the graph, so they
 * travel only in the `X-Sdlc-Context-Manifest` header ([withMoment]); a body never holds them, which
 * is what keeps the same request on the same graph byte-identical (FR8).
 */
data class PackManifest(
    val candidates: Int,
    val includedNodes: Int,
    val includedEdges: Int,
    val includedStubs: Int,
    val excluded: PackExclusions,
    val requested: PackBudget,
    val used: BudgetUsed,
    val estimator: String,
    val asOf: Instant?,
    val policyRevision: String?,
    val citations: Map<String, PackCitation>,
    val freshness: Map<String, Long?>? = null,
    val generatedAt: Instant? = null,
    val packHash: String? = null,
) {
    /** The manifest the header carries: this one, with the moment it was made and the hash of the body. */
    fun withMoment(
        freshness: Map<String, Long?>,
        generatedAt: Instant,
        packHash: String,
    ) = copy(freshness = freshness.toSortedMap(), generatedAt = generatedAt, packHash = packHash)

    /** As JSON writes it, every key in a fixed order and nothing absent written as null. */
    fun toMap(): Map<String, Any?> {
        val budget =
            linkedMapOf<String, Any?>(
                "requested" to
                    linkedMapOf<String, Any?>().apply {
                        requested.maxTokens?.let { put("maxTokens", it) }
                        requested.maxBytes?.let { put("maxBytes", it) }
                        requested.maxNodes?.let { put("maxNodes", it) }
                    },
                "used" to linkedMapOf("nodes" to used.nodes, "tokens" to used.tokens, "bytes" to used.bytes),
                "estimator" to estimator,
            )
        val map =
            linkedMapOf(
                "candidates" to candidates,
                "included" to linkedMapOf("nodes" to includedNodes, "edges" to includedEdges, "stubs" to includedStubs),
                "excluded" to
                    linkedMapOf(
                        "belowConfidence" to excluded.belowConfidence,
                        "byPolicy" to excluded.byPolicy,
                        "overBudget" to excluded.overBudget.map { linkedMapOf("nodeId" to it.nodeId, "score" to it.score) },
                        "overBudgetCount" to excluded.overBudgetCount,
                        "truncatedCandidates" to excluded.truncatedCandidates,
                    ),
                "budget" to budget,
                "asOf" to asOf?.toString(),
                "policyRevision" to policyRevision,
                "citations" to citations.entries.associateTo(linkedMapOf()) { (cite, citation) -> cite to citation.toMap() },
                "freshness" to freshness,
                "generatedAt" to generatedAt?.toString(),
                "packHash" to packHash,
            )
        return map.filterValues { it != null }
    }

    companion object {
        /** How many of the nodes the budget left out the manifest names, best first. */
        const val OVER_BUDGET_LISTED = 20
    }
}

/** A node as a pack cites it: `n1`, `n2`, ... in the order the pack holds them. */
data class CitedNode(
    val cite: String,
    val node: PackNode,
) {
    val id: String get() = node.node.id
}

/** An edge between two nodes a pack holds, cited `e1`, `e2`, ... in the order a rendering writes them. */
data class CitedEdge(
    val cite: String,
    val edge: PackEdge,
    val from: CitedNode,
    val to: CitedNode,
)

/**
 * An edge from a node the pack holds to one it left out (#79, FR4, `include.stubs`): the far node is
 * named, with its relevance, but not described. [outgoing] says the edge leaves [near].
 */
data class PackStub(
    val cite: String,
    val edge: PackEdge,
    val near: CitedNode,
    val far: PackNode,
    val outgoing: Boolean,
)

/**
 * Everything a rendering writes (#79): the request, what #96 says of the walk, the nodes in pack
 * order with the edges between them and the stubs, and the manifest as the body carries it.
 */
data class PackContents(
    val request: PackRequest,
    val template: String?,
    val reached: Int,
    val truncated: Boolean,
    val cut: Int,
    val nodes: List<CitedNode>,
    val edges: List<CitedEdge>,
    val stubs: List<PackStub>,
    val manifest: PackManifest,
) {
    val anchors: List<CitedNode> get() = nodes.filter { it.node.anchor }
}

/** A rendered pack: its body, how it is written, and its manifest as the header carries it. */
data class RenderedPack(
    val body: String,
    val format: PackFormat,
    val manifest: PackManifest,
)
