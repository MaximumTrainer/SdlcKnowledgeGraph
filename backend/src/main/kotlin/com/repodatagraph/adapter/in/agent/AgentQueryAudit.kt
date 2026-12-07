package com.repodatagraph.adapter.`in`.agent

import com.repodatagraph.observability.LogEvents
import io.micrometer.core.instrument.MeterRegistry

/**
 * One question an agent put to the graph (#31 FR6): through which surface, which query or tool, as
 * whom, and how it ended. Every answer and every refusal is recorded, so an operator can see what
 * agents ask and what they were refused.
 *
 * @param surface `graphql` for a persisted query, `mcp` for a tool call.
 * @param outcome `ok`, or the refusal's kind: invalid, unauthenticated, forbidden, not_found,
 *   conflict, rate_limited, unavailable or error.
 */
data class AgentQueryEvent(
    val surface: String,
    val name: String,
    val persistedQueryId: String?,
    val subject: String,
    val kind: String,
    val outcome: String,
    val durationMs: Long,
    val requestId: String?,
)

/** Where agent questions are recorded. */
fun interface AgentQueryAudit {
    fun record(event: AgentQueryEvent)
}

/**
 * The audit as a log event, `agent.query`, and a counter, `sdlc_agent_queries_total{surface, name,
 * kind, outcome}`. The name is a persisted query's or a tool's, both of them a fixed list, so the
 * counter's cardinality is bounded.
 */
class LogAgentQueryAudit(
    private val meters: MeterRegistry?,
) : AgentQueryAudit {
    override fun record(event: AgentQueryEvent) {
        LogEvents.agentQuery(
            event.surface,
            event.name,
            event.persistedQueryId.orEmpty(),
            event.subject,
            event.kind,
            event.outcome,
            event.durationMs.toInt(),
        )
        meters
            ?.counter(
                METRIC,
                "surface",
                event.surface,
                "name",
                event.name,
                "kind",
                event.kind,
                "outcome",
                event.outcome,
            )?.increment()
    }

    companion object {
        const val METRIC = "sdlc_agent_queries"
    }
}
