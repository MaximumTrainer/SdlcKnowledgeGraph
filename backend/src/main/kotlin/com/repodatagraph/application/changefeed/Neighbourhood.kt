package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.Direction
import com.repodatagraph.domain.model.NeighbourStep
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.port.out.GraphStore

/**
 * The nodes around a node, by id, and whether a limit cut the walk short (#76, FR7). The node itself
 * is not among [ids].
 */
data class Neighbourhood(
    val ids: Set<String>,
    val truncated: Boolean,
)

/** Reads a node's neighbourhood when a page or a delivery is made, so it follows the graph as it changes. */
fun interface NeighbourhoodResolver {
    fun around(
        nodeId: String,
        depth: Int,
    ): Neighbourhood
}

/**
 * The neighbourhood from the graph: the current neighbours [depth] hops out along any edge in either
 * direction, at most [limit] per hop.
 */
class GraphNeighbourhoodResolver(
    private val graph: GraphStore,
    private val limit: Int = ChangeFeedSettings.DEFAULT_NEIGHBOURHOOD_LIMIT,
) : NeighbourhoodResolver {
    override fun around(
        nodeId: String,
        depth: Int,
    ): Neighbourhood {
        val root = NodeKey.parse(nodeId)
        val reached = linkedSetOf<String>()
        var frontier = listOf(root)
        var truncated = false
        repeat(depth) {
            if (frontier.isEmpty()) return@repeat
            val hop = graph.neighbourhood(frontier, NeighbourStep(emptySet(), emptySet(), Direction.BOTH, limit))
            truncated = truncated || hop.truncated
            val next = hop.hops.map { it.other.key }.filter { it != root && reached.add(it.id) }
            frontier = next
        }
        return Neighbourhood(reached, truncated)
    }
}
