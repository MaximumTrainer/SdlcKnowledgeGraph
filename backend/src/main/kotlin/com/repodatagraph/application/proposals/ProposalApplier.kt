package com.repodatagraph.application.proposals

import com.repodatagraph.domain.exception.NodeNotFoundException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.ProposalCannotApplyException
import com.repodatagraph.domain.model.AppliedFact
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.GraphStore
import org.springframework.stereotype.Component

/**
 * Writes an accepted proposal's fact (#74, FR6) through the graph store, with the provenance the
 * decision gives it and the proposal's id as its source id. A node is linked PROPOSED_BY to the
 * proposal it came from; a relationship is traced by its source id. Properties the proposal does not
 * name are kept. A relationship whose end the graph no longer holds is refused whole, writing nothing.
 */
@Component
class ProposalApplier(
    private val graphStore: GraphStore,
) {
    fun apply(
        proposal: Proposal,
        provenance: Provenance,
    ): AppliedFact {
        val sourced = provenance.copy(sourceId = proposal.id)
        return try {
            when (proposal.kind) {
                ProposalKind.EDGE -> edge(proposal, sourced)
                ProposalKind.NODE -> node(proposal, sourced)
            }
        } catch (missing: NodeNotFoundException) {
            throw ProposalCannotApplyException(missing.missing.map { PropertyError(endOf(proposal, it), "${it.id} not found") })
        }
    }

    private fun edge(
        proposal: Proposal,
        provenance: Provenance,
    ): AppliedFact {
        val payload = proposal.payload
        val from = NodeKey.parse(requireNotNull(payload.fromId))
        val to = NodeKey.parse(requireNotNull(payload.toId))
        val gone =
            listOf("fromId" to from, "toId" to to)
                .filter { (_, key) -> graphStore.findNode(key) == null }
                .map { (field, key) -> PropertyError(field, "${key.id} not found") }
        if (gone.isNotEmpty()) throw ProposalCannotApplyException(gone)
        val existing = graphStore.findEdge(payload.type, from, to)
        graphStore.upsertEdge(GraphEdge(payload.type, from, to, existing?.props.orEmpty() + payload.props, provenance))
        return AppliedFact(proposal.targetKey, ChangedEdge(payload.type, from.id, to.id))
    }

    private fun node(
        proposal: Proposal,
        provenance: Provenance,
    ): AppliedFact {
        val key = NodeKey.parse(proposal.targetKey)
        val existing = graphStore.findNode(key)
        graphStore.upsertNode(GraphNode(key, existing?.props.orEmpty() + proposal.payload.props, provenance))
        graphStore.upsertEdge(GraphEdge(PROPOSED_BY, key, NodeKey(PROPOSAL, proposal.id), emptyMap(), provenance))
        return AppliedFact(key.id, null)
    }

    private fun endOf(
        proposal: Proposal,
        key: NodeKey,
    ): String =
        when (key.id) {
            proposal.payload.fromId -> "fromId"
            proposal.payload.toId -> "toId"
            else -> "targetKey"
        }

    companion object {
        const val PROPOSED_BY = "PROPOSED_BY"
        const val PROPOSAL = "Proposal"
    }
}
