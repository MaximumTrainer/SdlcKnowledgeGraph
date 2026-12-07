package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.CitedEdge
import com.repodatagraph.domain.model.CitedNode
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackStub

/**
 * Writes a context pack in one [format] (#79, FR5, FR6), by rules, so the same contents are always
 * the same bytes.
 *
 * [node], [edge] and [stub] are the text each adds to the body, so a pack can be filled to its budget
 * one node at a time without writing the whole body for every candidate; [render] writes the body.
 */
interface PackRenderer {
    val format: PackFormat

    fun node(
        node: CitedNode,
        include: PackInclude,
    ): String

    fun edge(
        edge: CitedEdge,
        include: PackInclude,
    ): String

    fun stub(
        stub: PackStub,
        include: PackInclude,
    ): String

    fun render(contents: PackContents): String
}
