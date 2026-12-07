package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.GraphNode

/**
 * Finding a node without knowing its key (#97 FR-2, #31 FR7): resolving an identifier in any form a
 * system writes it, and searching by part of a name.
 */
interface NodeLookupUseCase {
    /** The one node [identifier] names, or null when it names none. */
    fun resolve(identifier: String): GraphNode?

    /** Nodes whose name or key holds [text], nearest match first; at most [limit], and never more than 50. */
    fun search(
        text: String,
        type: String?,
        limit: Int,
    ): List<GraphNode>
}
