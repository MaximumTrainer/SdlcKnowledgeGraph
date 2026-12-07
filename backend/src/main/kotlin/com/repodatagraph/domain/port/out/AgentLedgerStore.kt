package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.Consulted
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.LedgerEntry
import com.repodatagraph.domain.model.OutcomeKind
import com.repodatagraph.domain.model.OutcomeLink
import com.repodatagraph.domain.model.RunCursor
import com.repodatagraph.domain.model.RunFilter
import com.repodatagraph.domain.model.RunStatus
import java.time.Instant

/** Runs, their decisions and the decisions' outcomes (#78, ADR-0026). */
@Suppress("TooManyFunctions") // One per ledger operation.
interface AgentLedgerStore {
    fun createRun(run: AgentRun)

    fun findRun(id: String): AgentRun?

    /** Ends [id] as [status] at [at] if it is still running; false, with nothing written, when it was not. */
    fun finishRun(
        id: String,
        status: RunStatus,
        at: Instant,
    ): Boolean

    /**
     * Replaces what [id] consulted with [consulted] and counts one more query, if it has counted
     * [expectedQueryCount] so far; false, with nothing written, when another query got there first.
     */
    fun recordConsulted(
        id: String,
        expectedQueryCount: Int,
        consulted: List<Consulted>,
    ): Boolean

    /** Records [decision] in its run with the edges to its target and citations, and counts it on the run. */
    fun createDecision(decision: Decision)

    /** [runId]'s decisions, in the order they were made, with their outcomes. */
    fun decisionsOf(runId: String): List<Decision>

    /** Up to [limit] runs [filter] admits, newest first, after [after]. */
    fun runs(
        filter: RunFilter,
        after: RunCursor?,
        limit: Int,
    ): List<AgentRun>

    /**
     * Up to [limit] decisions newest first that acted on or cited [nodeId], or at [depth] 1 a node one
     * relationship from it, made since [since].
     */
    fun activity(
        nodeId: String,
        depth: Int,
        since: Instant?,
        limit: Int,
    ): List<LedgerEntry>

    /**
     * The decisions that acted on one of [targets] after [after] and up to [before], or whose outcome
     * is [outcomeOf], newest first: what agents did before a deployment failed (#78 FR6).
     */
    fun precedingDecisions(
        targets: Set<String>,
        outcomeOf: String,
        after: Instant?,
        before: Instant,
    ): List<LedgerEntry>

    /** Links [nodeId] to the decision [decisionRef] names, as [kind], observed at [observedAt]. */
    fun linkOutcome(
        decisionRef: String,
        nodeId: String,
        kind: OutcomeKind,
        observedAt: Instant,
    ): OutcomeLink

    /** Marks every run still running that started before [cutoff] abandoned at [at], and answers them. */
    fun abandonStartedBefore(
        cutoff: Instant,
        at: Instant,
    ): List<AgentRun>
}
