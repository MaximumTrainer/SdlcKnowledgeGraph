package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.EvalRun

/** The answer-quality harness's published runs (#32 FR8, ADR-0027). */
interface EvalRunUseCase {
    /** Keeps [report], a report as the harness writes it, as the latest run. */
    fun record(report: Map<String, Any?>): EvalRun

    /** The latest run, or null when none was published. */
    fun latest(): EvalRun?

    /** The [limit] latest runs, newest first. */
    fun runs(limit: Int): List<EvalRun>
}
