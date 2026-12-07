package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.ContextPack
import com.repodatagraph.domain.model.ContextPackQuery
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.RenderedPack

/** The bounded subgraph a task needs (#96), and the same cut to a budget and written for a prompt (#79). */
interface ContextPackUseCase {
    /** A registry template walked from one node, the pack as data (#96). */
    fun contextPack(query: ContextPackQuery): ContextPack

    /** A pack around a template's start or anchors, policy-filtered, ranked, cut to its budget and rendered (#79). */
    fun render(request: PackRequest): RenderedPack
}
