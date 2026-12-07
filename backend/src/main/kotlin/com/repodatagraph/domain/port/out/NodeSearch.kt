package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.GraphNode

/** Finding nodes by part of their name or key (#97 FR-2 `find_node`). */
interface NodeSearch {
    /**
     * The nodes whose key or name holds [text], case-insensitive: exact matches first, then those
     * that start with it, then the rest, shorter keys first. Only of [type] when one is given, and
     * never of a meta type unless asked for by name. At most [limit].
     */
    fun search(
        text: String,
        type: String?,
        limit: Int,
    ): List<GraphNode>
}
