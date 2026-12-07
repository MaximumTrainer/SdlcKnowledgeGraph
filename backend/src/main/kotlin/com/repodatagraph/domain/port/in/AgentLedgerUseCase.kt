package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.ActivityQuery
import com.repodatagraph.domain.model.AgentActivity
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionSubmission
import com.repodatagraph.domain.model.RunDetail
import com.repodatagraph.domain.model.RunListQuery
import com.repodatagraph.domain.model.RunPage
import com.repodatagraph.domain.model.RunStart

/**
 * The agent decision ledger (#78, ADR-0026): what an agent or service did, decision by decision, with
 * the facts each relied on, and the reads that show it.
 */
interface AgentLedgerUseCase {
    /** Starts a run owned by the calling agent or service. */
    fun start(request: RunStart): AgentRun

    /** Records a decision in the caller's own running run, its citations stamped with what the graph holds now. */
    fun decide(
        runId: String,
        submission: DecisionSubmission,
    ): Decision

    /** Finishes the caller's own running run as succeeded, failed or abandoned. */
    fun finish(
        runId: String,
        status: String?,
    ): AgentRun

    /** Adds [nodeIds], answered by [query], to what the caller's own running run consulted. */
    fun consulted(
        runId: String,
        nodeIds: List<String>,
        query: String?,
    )

    /** The caller's own running run, refused as a write to it would be: for X-Sdlc-Run-Id before a query runs. */
    fun openRun(runId: String): AgentRun

    fun runs(query: RunListQuery): RunPage

    fun run(id: String): RunDetail

    fun activity(query: ActivityQuery): AgentActivity
}
