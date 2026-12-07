package com.repodatagraph.application.agents

import java.time.Duration

/**
 * The ledger's bounds (#78, ADR-0026).
 *
 * @param runTimeout how long a run may stay open before the abandonment job marks it abandoned
 * @param maxConsulted how many of the node ids a run's queries answered are kept, most recent first
 * @param maxCites how many facts one decision may cite, and how many relationships
 */
data class AgentLedgerSettings(
    val runTimeout: Duration = Duration.ofHours(DEFAULT_RUN_TIMEOUT_HOURS),
    val maxConsulted: Int = DEFAULT_MAX_CONSULTED,
    val maxCites: Int = DEFAULT_MAX_CITES,
) {
    companion object {
        const val DEFAULT_RUN_TIMEOUT_HOURS = 6L
        const val DEFAULT_MAX_CONSULTED = 500
        const val DEFAULT_MAX_CITES = 500
    }
}
