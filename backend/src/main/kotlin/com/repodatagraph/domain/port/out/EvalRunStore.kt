package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.EvalRun

/** Where published evaluation runs are kept (#32 FR8): EvalRun meta nodes. */
interface EvalRunStore {
    fun save(run: EvalRun)

    /** The run that ran last, or null when none was published. */
    fun latest(): EvalRun?

    /** The [limit] runs that ran last, newest first. */
    fun recent(limit: Int): List<EvalRun>
}
