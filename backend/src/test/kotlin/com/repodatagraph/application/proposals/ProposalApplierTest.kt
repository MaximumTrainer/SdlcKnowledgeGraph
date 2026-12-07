package com.repodatagraph.application.proposals

import com.repodatagraph.domain.exception.NodeNotFoundException
import com.repodatagraph.domain.exception.ProposalCannotApplyException
import com.repodatagraph.domain.model.AppliedFact
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Principal
import com.repodatagraph.domain.model.PrincipalType
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalOp
import com.repodatagraph.domain.model.ProposalPayload
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.GraphStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant

/**
 * Writing an accepted proposal (#74, FR6): through the graph store, with the provenance the decision
 * gives it and the proposal as its source id, a node linked PROPOSED_BY to the proposal it came from;
 * and a proposal the graph can no longer take - an end deleted since - refused whole, writing nothing.
 */
class ProposalApplierTest {
    private val graphStore: GraphStore = mock()
    private val applier = ProposalApplier(graphStore)
    private val now = Instant.parse("2026-12-07T10:00:00Z")
    private val manual = Provenance.manual(now, Principal("alice", PrincipalType.USER))

    private val payments = NodeKey("Repository", "github.com/acme/payments")
    private val sharedLib = NodeKey("Repository", "github.com/acme/shared-lib")

    private val edgeProposal =
        Proposal(
            id = "p-1",
            kind = ProposalKind.EDGE,
            payload = ProposalPayload("DEPENDS_ON", mapOf("kind" to "library"), payments.id, sharedLib.id),
            status = ProposalStatus.PENDING,
            targetKey = "DEPENDS_ON:${payments.id}>${sharedLib.id}",
            proposedBy = "copilot",
            proposedByKind = "agent",
            confidence = 0.9,
            rationale = null,
            evidence = emptyList(),
            createdAt = now,
        )

    private val nodeProposal =
        edgeProposal.copy(
            id = "p-2",
            kind = ProposalKind.NODE,
            payload = ProposalPayload("Team", mapOf("name" to "payments", "email" to "payments@acme.example")),
            targetKey = "Team:payments",
        )

    private fun exists(vararg keys: NodeKey) {
        keys.forEach { key -> whenever(graphStore.findNode(key)).thenReturn(GraphNode(key, emptyMap(), manual)) }
    }

    @Test
    fun `an edge is written with the decision's provenance, sourced to the proposal`() {
        exists(payments, sharedLib)
        whenever(graphStore.upsertEdge(any())).thenAnswer { it.arguments[0] }

        val applied = applier.apply(edgeProposal, manual)

        val written = argumentCaptor<GraphEdge>()
        verify(graphStore).upsertEdge(written.capture())
        assertEquals("DEPENDS_ON", written.firstValue.type)
        assertEquals(payments, written.firstValue.from)
        assertEquals(sharedLib, written.firstValue.to)
        assertEquals(mapOf("kind" to "library"), written.firstValue.props)
        assertEquals("manual", written.firstValue.provenance.sourceSystem)
        assertEquals(1.0, written.firstValue.provenance.confidence)
        assertEquals(false, written.firstValue.provenance.inferred)
        assertEquals("alice", written.firstValue.provenance.writtenBy)
        assertEquals("p-1", written.firstValue.provenance.sourceId)
        assertEquals(AppliedFact(edgeProposal.targetKey, ChangedEdge("DEPENDS_ON", payments.id, sharedLib.id)), applied)
    }

    @Test
    fun `an update of an edge keeps the properties the proposal did not name`() {
        exists(payments, sharedLib)
        whenever(graphStore.findEdge("DEPENDS_ON", payments, sharedLib))
            .thenReturn(GraphEdge("DEPENDS_ON", payments, sharedLib, mapOf("kind" to "api", "version" to "1.0"), manual))
        whenever(graphStore.upsertEdge(any())).thenAnswer { it.arguments[0] }

        applier.apply(edgeProposal.copy(payload = edgeProposal.payload.copy(op = ProposalOp.UPDATE)), manual)

        val written = argumentCaptor<GraphEdge>()
        verify(graphStore).upsertEdge(written.capture())
        assertEquals(mapOf("kind" to "library", "version" to "1.0"), written.firstValue.props)
    }

    @Test
    fun `a node is written at its key and linked PROPOSED_BY to the proposal`() {
        whenever(graphStore.upsertNode(any())).thenAnswer { it.arguments[0] }
        whenever(graphStore.upsertEdge(any())).thenAnswer { it.arguments[0] }

        val applied = applier.apply(nodeProposal, manual)

        val node = argumentCaptor<GraphNode>()
        verify(graphStore).upsertNode(node.capture())
        assertEquals(NodeKey("Team", "payments"), node.firstValue.key)
        assertEquals("payments@acme.example", node.firstValue.props["email"])
        assertEquals("p-2", node.firstValue.provenance.sourceId)
        val link = argumentCaptor<GraphEdge>()
        verify(graphStore).upsertEdge(link.capture())
        assertEquals("PROPOSED_BY", link.firstValue.type)
        assertEquals(NodeKey("Team", "payments"), link.firstValue.from)
        assertEquals(NodeKey("Proposal", "p-2"), link.firstValue.to)
        assertEquals(AppliedFact("Team:payments", null), applied)
    }

    @Test
    fun `an update of a node keeps the properties the proposal did not name`() {
        val team = NodeKey("Team", "payments")
        whenever(graphStore.findNode(team)).thenReturn(GraphNode(team, mapOf("name" to "payments", "slack" to "#payments"), manual))
        whenever(graphStore.upsertNode(any())).thenAnswer { it.arguments[0] }
        whenever(graphStore.upsertEdge(any())).thenAnswer { it.arguments[0] }

        applier.apply(nodeProposal.copy(payload = nodeProposal.payload.copy(op = ProposalOp.UPDATE)), manual)

        val node = argumentCaptor<GraphNode>()
        verify(graphStore).upsertNode(node.capture())
        assertEquals("#payments", node.firstValue.props["slack"])
        assertEquals("payments@acme.example", node.firstValue.props["email"])
    }

    @Test
    fun `an edge whose end is gone cannot be applied, and nothing is written`() {
        exists(payments)

        val failure = assertThrows<ProposalCannotApplyException> { applier.apply(edgeProposal, manual) }

        assertEquals(listOf("toId"), failure.errors.map { it.field })
        verify(graphStore, never()).upsertEdge(any())
    }

    @Test
    fun `a store that refuses the write for a missing node is the same refusal`() {
        exists(payments, sharedLib)
        whenever(graphStore.upsertEdge(any())).thenThrow(NodeNotFoundException(listOf(sharedLib)))

        val failure = assertThrows<ProposalCannotApplyException> { applier.apply(edgeProposal, manual) }

        assertEquals(sharedLib.id + " not found", failure.errors.single().message)
        verify(graphStore, times(1)).upsertEdge(any())
    }
}
