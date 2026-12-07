package com.repodatagraph.application.agents

import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.OutcomeKind
import com.repodatagraph.domain.model.OutcomeLink
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.AgentLedgerStore
import com.repodatagraph.observability.AgentLedgerMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant

/**
 * Outcome linking (#78 FR4): a deployment, pull request, incident or proposal that names a decision
 * is linked to it as what came of it; a name no decision holds is counted and left alone.
 */
class OutcomeLinkerTest {
    private val store = mock<AgentLedgerStore>()
    private val meters = SimpleMeterRegistry()
    private val linker = OutcomeLinker(store, AgentLedgerMetrics(meters))
    private val observed = Instant.parse("2026-12-01T11:00:00Z")

    @Test
    fun `a failed deployment naming a decision is linked as deployment failed`() {
        whenever(store.linkOutcome(eq("ref-1"), any(), any(), any())).thenReturn(OutcomeLink.LINKED)

        linker.afterWrite(node("Deployment", "ghcr.io/acme/payments#production", mapOf("status" to "FAILED", "decisionRef" to "ref-1")))

        verify(store).linkOutcome("ref-1", "Deployment:ghcr.io/acme/payments#production", OutcomeKind.DEPLOYMENT_FAILED, observed)
        assertEquals(
            1.0,
            meters
                .get("sdlc.agent.outcomes")
                .tags("outcome_kind", "deployment.failed")
                .counter()
                .count(),
        )
    }

    @Test
    fun `an unknown correlation id is counted and nothing is written`() {
        whenever(store.linkOutcome(any(), any(), any(), any())).thenReturn(OutcomeLink.UNMATCHED)

        linker.afterWrite(node("Incident", "servicenow:acme:INC1", mapOf("state" to "New", "decisionRef" to "nobody")))

        assertEquals(1.0, meters.get("sdlc.agent.outcomes.unmatched").counter().count())
    }

    @Test
    fun `stating the same outcome again is not counted again`() {
        whenever(store.linkOutcome(any(), any(), any(), any())).thenReturn(OutcomeLink.UNCHANGED)

        linker.afterWrite(node("PullRequest", "github.com/acme/payments#7", mapOf("state" to "open", "decisionRef" to "ref-1")))

        assertEquals(
            0.0,
            meters
                .get("sdlc.agent.outcomes")
                .tags("outcome_kind", "pr.opened")
                .counter()
                .count(),
        )
    }

    @Test
    fun `a node naming no decision, or of a type with no outcome, is not looked up`() {
        linker.afterWrite(node("Deployment", "a#b", mapOf("status" to "SUCCESS")))
        linker.afterWrite(node("Repository", "github.com/acme/payments", mapOf("decisionRef" to "ref-1")))

        verify(store, never()).linkOutcome(any(), any(), any(), any())
    }

    private fun node(
        type: String,
        key: String,
        props: Map<String, Any?>,
    ) = GraphNode(
        NodeKey(type, key),
        props,
        Provenance(sourceSystem = "github-actions", ingestedAt = observed, observedAt = observed, validFrom = observed),
    )
}
