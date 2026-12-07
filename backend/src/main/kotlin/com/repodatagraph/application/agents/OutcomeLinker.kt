package com.repodatagraph.application.agents

import com.repodatagraph.domain.model.DecisionRefMatcher
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.OutcomeKindMapper
import com.repodatagraph.domain.model.OutcomeLink
import com.repodatagraph.domain.port.out.AgentLedgerStore
import com.repodatagraph.observability.AgentLedgerMetrics
import com.repodatagraph.observability.LogEvents

/**
 * Offered every node a writer has just written, so one that names an agent decision is linked to it
 * (#78 FR4). Connectors offer what they write through the delta writer, the node API what it writes.
 */
fun interface OutcomeHook {
    fun afterWrite(node: GraphNode)

    companion object {
        val NONE = OutcomeHook { }
    }
}

/**
 * Outcome linking (#78 FR4, ADR-0026): a Deployment, PullRequest, Incident or Proposal whose
 * `decisionRef` names a decision is linked to it with `OUTCOME_OF`, its kind read from the node's own
 * status. A ref no decision holds is counted in `sdlc_agent_outcomes_unmatched_total` and otherwise
 * ignored: the writer's fact is written whatever the ledger makes of it, and linking never fails it.
 */
class OutcomeLinker(
    private val store: AgentLedgerStore,
    private val metrics: AgentLedgerMetrics,
) : OutcomeHook {
    override fun afterWrite(node: GraphNode) {
        val ref = DecisionRefMatcher.of(node.props[DECISION_REF]?.toString()).takeIf { node.type in OutcomeKindMapper.OUTCOME_TYPES }
        val kind = ref?.let { OutcomeKindMapper.of(node.type, node.props) } ?: return
        val observedAt = node.provenance.observedAt ?: node.provenance.ingestedAt
        when (store.linkOutcome(checkNotNull(ref), node.key.id, kind, observedAt)) {
            OutcomeLink.LINKED -> {
                metrics.outcome(kind.wireName)
                LogEvents.agentOutcomeLinked(node.key.id, kind.wireName, true)
            }
            OutcomeLink.UNMATCHED -> {
                metrics.unmatched()
                LogEvents.agentOutcomeLinked(node.key.id, kind.wireName, false)
            }
            OutcomeLink.UNCHANGED -> Unit
        }
    }

    private companion object {
        const val DECISION_REF = "decisionRef"
    }
}
