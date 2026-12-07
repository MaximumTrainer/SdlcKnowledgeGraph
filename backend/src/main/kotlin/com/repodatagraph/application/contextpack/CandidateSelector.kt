package com.repodatagraph.application.contextpack

import com.repodatagraph.application.impact.PathConfidence
import com.repodatagraph.application.neighbourhood.SubgraphMapper
import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.exception.AnchorsNotFoundException
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.model.CandidatePath
import com.repodatagraph.domain.model.Direction
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.ImpactDirection
import com.repodatagraph.domain.model.ImpactSpec
import com.repodatagraph.domain.model.NeighbourStep
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PathStep
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.`in`.ImpactUseCase
import com.repodatagraph.domain.port.`in`.NodeLookupUseCase
import com.repodatagraph.domain.port.out.GraphStore
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * What a pack around anchors chooses from (#79, FR2): the union of each anchor's neighbourhood, a
 * breadth-first walk of [PackSelection.Anchors.depth] hops along the edge and node types asked for
 * (the registry's own bookkeeping types left out unless one is named, as the graph view leaves them),
 * and with `includeImpact` the nodes a change to each anchor reaches (#21).
 *
 * The policy sees every node as it is reached ([PackVisibility]); one it hides is neither kept nor
 * walked through, so nothing is reached by way of what the caller may not see. Each node keeps every
 * path that reached it at the distance it was first reached from each anchor; which explains it is
 * decided after. Once more than `contextpack.candidate-limit` nodes are reached the walk stops, the
 * nearest are kept, and the candidates are marked truncated.
 */
@Component
class CandidateSelector(
    private val graphStore: GraphStore,
    private val registry: OntologyRegistry,
    private val lookup: NodeLookupUseCase,
    // GraphQueryService delegates to the same service, so both are ImpactUseCases; this is the one.
    @Qualifier("impactAnalysisService") private val impact: ImpactUseCase,
    private val properties: ContextPackProperties = ContextPackProperties(),
) {
    /** The anchors, every path from one of them to a candidate, the edges among them, and whether the walk stopped short. */
    data class Candidates(
        val anchors: List<GraphNode>,
        val paths: List<CandidatePath>,
        val edges: Collection<GraphEdge>,
        val truncated: Boolean,
    )

    fun select(
        selection: PackSelection.Anchors,
        asOf: Instant?,
        includeRetired: Boolean,
        visibility: PackVisibility,
    ): Candidates {
        if (selection.includeImpact && asOf != null) {
            throw InvalidQueryParameterException(
                "includeImpact",
                "includeImpact reads the graph as it is now, so it cannot be combined with asOf",
            )
        }
        val step = step(selection, asOf, includeRetired && asOf == null)
        val anchors = resolve(selection.anchors, asOf)
        visibility.requireVisible(anchors)

        val walk = Walk(anchors.map { it.id }.toSet())
        anchors.forEach { anchor -> walk.from(anchor, selection.depth, step, visibility) }
        if (selection.includeImpact) anchors.forEach { walk.impact(it, selection, visibility) }
        walk.join(step)
        return Candidates(anchors, walk.paths(), walk.edges.values, walk.truncated)
    }

    /** Each anchor as a node: a node id, or any identifier `GET /api/v1/resolve` reads; every one missing is named. */
    private fun resolve(
        identifiers: List<String>,
        asOf: Instant?,
    ): List<GraphNode> {
        val missing = mutableListOf<String>()
        val found =
            identifiers.mapNotNull { identifier ->
                val key = nodeKey(identifier) ?: lookup.resolve(identifier)?.key
                val node = key?.let { if (asOf == null) graphStore.findNode(it) else graphStore.findNode(it, asOf) }
                if (node == null) missing += key?.id ?: identifier
                node
            }
        if (missing.isNotEmpty()) throw AnchorsNotFoundException(missing)
        return found.distinctBy { it.id }
    }

    private fun nodeKey(identifier: String): NodeKey? {
        val key = runCatching { NodeKey.parse(identifier) }.getOrNull() ?: return null
        return key.takeIf { registry.isKnownNodeType(it.type) }
    }

    /** The store step every hop takes, its edge and node types checked against the registry. */
    private fun step(
        selection: PackSelection.Anchors,
        asOf: Instant?,
        includeRetired: Boolean,
    ): NeighbourStep {
        selection.edgeTypes.firstOrNull { registry.edgeType(it) == null }?.let {
            throw InvalidQueryParameterException("edgeTypes", "unknown edge type '$it'")
        }
        selection.nodeTypes.firstOrNull { !registry.isKnownNodeType(it) }?.let {
            throw InvalidQueryParameterException("nodeTypes", "unknown node type '$it'")
        }
        val nodeTypes = selection.nodeTypes.ifEmpty { registry.allNodeTypes().filterNot { it.meta }.mapTo(linkedSetOf()) { it.name } }
        return NeighbourStep(
            edgeTypes = selection.edgeTypes,
            nodeTypes = nodeTypes,
            direction = selection.direction,
            limit = ROWS_PER_STEP,
            asOf = asOf,
            includeRetired = includeRetired,
        )
    }

    /** The paths and edges found so far, across every anchor. */
    private inner class Walk(
        private val anchorIds: Set<String>,
    ) {
        val byNode = linkedMapOf<String, MutableList<CandidatePath>>()
        val edges = linkedMapOf<String, GraphEdge>()
        var truncated = false
        private val nodes = linkedMapOf<String, GraphNode>()

        fun from(
            anchor: GraphNode,
            depth: Int,
            step: NeighbourStep,
            visibility: PackVisibility,
        ) {
            val reached = hashMapOf(anchor.id to CandidatePath(anchor, emptyList()))
            var frontier = listOf(anchor)
            var hops = depth
            while (hops-- > 0) {
                if (frontier.isEmpty() || full()) break
                val found = graphStore.neighbourhood(frontier.map { it.key }, step)
                if (found.truncated) truncated = true
                val next = linkedMapOf<String, CandidatePath>()
                found.hops.forEach { hop ->
                    edges.putIfAbsent(SubgraphMapper.edgeId(hop.edge), hop.edge)
                    val near = if (hop.direction == Direction.OUTGOING) hop.edge.from else hop.edge.to
                    val trail = reached[near.id] ?: return@forEach
                    if (hop.other.id in reached) return@forEach
                    val taken = PathStep(hop.edge.type, near.id, hop.other.id, hop.edge.provenance.confidence, hop.edge.provenance.inferred)
                    val path = CandidatePath(hop.other, trail.steps + taken)
                    next.merge(hop.other.id, path) { kept, offered -> if (BEST.compare(offered, kept) < 0) offered else kept }
                }
                val visible = visibility.visible(next.values.map { it.target }).mapTo(hashSetOf()) { it.id }
                val kept = next.filterKeys { it in visible }
                kept.forEach { (id, path) ->
                    reached[id] = path
                    add(path)
                }
                frontier = kept.values.map { it.target }
            }
        }

        fun impact(
            anchor: GraphNode,
            selection: PackSelection.Anchors,
            visibility: PackVisibility,
        ) {
            val result = impact.impact(ImpactSpec(anchor.key, selection.depth, 0.0, ImpactDirection.DOWNSTREAM))
            if (result.truncated) truncated = true
            val typed = result.affected.filter { selection.nodeTypes.isEmpty() || it.node.type in selection.nodeTypes }
            val visible = visibility.visible(typed.map { it.node }).mapTo(hashSetOf()) { it.id }
            val hidden = visibility.hidden
            typed
                .filter { it.node.id in visible && it.path.none { step -> step.from in hidden || step.to in hidden } }
                .forEach { add(CandidatePath(it.node, it.path)) }
        }

        /** The edges between what was reached that no hop took: the last ring's, and the impact's. */
        fun join(step: NeighbourStep) {
            if (nodes.isEmpty()) return
            val within = nodes.keys + anchorIds
            val joined = graphStore.neighbourhood(nodes.values.map { it.key }, step.copy(within = within))
            if (joined.truncated) truncated = true
            joined.hops.forEach { edges.putIfAbsent(SubgraphMapper.edgeId(it.edge), it.edge) }
        }

        fun paths(): List<CandidatePath> {
            val kept = byNode.filterKeys { it !in anchorIds }
            if (kept.size <= properties.candidateLimit) return kept.values.flatten()
            truncated = true
            return kept.values
                .sortedWith(compareBy<List<CandidatePath>> { paths -> paths.minOf { it.steps.size } }.thenBy { it.first().target.id })
                .take(properties.candidateLimit)
                .flatten()
        }

        private fun add(path: CandidatePath) {
            if (path.target.id in anchorIds) return
            nodes.putIfAbsent(path.target.id, path.target)
            byNode.getOrPut(path.target.id) { mutableListOf() } += path
        }

        private fun full(): Boolean {
            if (byNode.size <= properties.candidateLimit) return false
            truncated = true
            return true
        }
    }

    private companion object {
        /** The rows one store step reads, as the neighbourhood reads them. */
        const val ROWS_PER_STEP = 10_000

        /** Of two paths to one node at one distance, the more confident, then the one whose steps sort first. */
        val BEST: Comparator<CandidatePath> =
            compareByDescending<CandidatePath> { PathConfidence.of(it.steps) }
                .thenBy { path -> path.steps.joinToString("|") { "${it.edge}>${it.to}" } }
    }
}
