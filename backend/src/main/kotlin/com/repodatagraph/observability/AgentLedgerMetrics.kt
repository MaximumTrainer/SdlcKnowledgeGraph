package com.repodatagraph.observability

import com.repodatagraph.domain.model.OutcomeKind
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * The agent decision ledger's counters (#78 FR8): runs by agent and how they ended, decisions by
 * agent and kind, and outcomes linked by kind, with those that named no decision counted apart.
 *
 * The agent label is a registered service principal's name, a set an administrator controls, never
 * a caller's free text. A decision's action is free text, so it is not a label.
 */
@Component
class AgentLedgerMetrics(
    private val meters: MeterRegistry,
) {
    private val unmatched: Counter =
        Counter
            .builder(UNMATCHED)
            .description("Outcomes that named a decision correlation id no decision holds")
            .register(meters)

    init {
        // Every kind from the start, so a dashboard's rate reads zero rather than nothing.
        OutcomeKind.entries.forEach { outcomes(it.wireName) }
    }

    fun run(
        agent: String,
        status: String,
    ) {
        Counter
            .builder(RUNS)
            .description("Agent runs started and finished, by agent and status")
            .tag(AGENT, agent)
            .tag(STATUS, status)
            .register(meters)
            .increment()
    }

    fun decision(
        agent: String,
        kind: String,
    ) {
        Counter
            .builder(DECISIONS)
            .description("Decisions agents recorded, by agent and kind")
            .tag(AGENT, agent)
            .tag(KIND, kind)
            .register(meters)
            .increment()
    }

    fun outcome(kind: String) = outcomes(kind).increment()

    private fun outcomes(kind: String): Counter =
        Counter
            .builder(OUTCOMES)
            .description("Outcomes linked to agent decisions, by what came of them")
            .tag(OUTCOME_KIND, kind)
            .register(meters)

    fun unmatched() = unmatched.increment()

    private companion object {
        const val RUNS = "sdlc.agent.runs"
        const val DECISIONS = "sdlc.agent.decisions"
        const val OUTCOMES = "sdlc.agent.outcomes"
        const val UNMATCHED = "sdlc.agent.outcomes.unmatched"
        const val AGENT = "agent"
        const val STATUS = "status"
        const val KIND = "kind"
        const val OUTCOME_KIND = "outcome_kind"
    }
}
