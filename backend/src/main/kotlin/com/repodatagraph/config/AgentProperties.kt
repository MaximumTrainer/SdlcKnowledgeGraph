package com.repodatagraph.config

import com.repodatagraph.application.agents.AgentLedgerSettings
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * `sdlc.agents`: the bounds of the agent query API and the MCP endpoint (#31 FR5, #97, ADR-0021).
 *
 * @param maxDepth SDLC_AGENT_MAX_DEPTH. The deepest selection a persisted query may make; a deeper one
 *   is refused before it runs.
 * @param maxComplexity SDLC_AGENT_MAX_COMPLEXITY. The most fields a persisted query may select.
 * @param maxResults SDLC_AGENT_MAX_RESULTS. The longest list an answer may hold; longer lists are cut,
 *   and the answer says how many items were.
 * @param rateLimit each caller's bucket: [RateLimit.burst] requests at once, refilled at
 *   [RateLimit.requestsPerMinute]. Zero for either turns the limit off.
 * @param mcpEnabled SDLC_MCP_ENABLED. Whether `/mcp` is served at all.
 * @param runTimeout SDLC_AGENT_RUN_TIMEOUT. How long an agent run may stay open before it is marked
 *   abandoned (#78, ADR-0026).
 * @param maxConsulted SDLC_AGENT_MAX_CONSULTED. How many node ids a run keeps of what its queries answered.
 * @param maxCites SDLC_AGENT_MAX_CITES. How many facts, and how many relationships, one decision may cite.
 * @param abandonInterval SDLC_AGENT_ABANDON_INTERVAL. How often open runs are checked against the timeout.
 */
@ConfigurationProperties(prefix = "sdlc.agents")
data class AgentProperties(
    val maxDepth: Int = 8,
    val maxComplexity: Int = 500,
    val maxResults: Int = 200,
    val rateLimit: RateLimit = RateLimit(),
    val mcpEnabled: Boolean = true,
    val runTimeout: Duration = Duration.ofHours(AgentLedgerSettings.DEFAULT_RUN_TIMEOUT_HOURS),
    val maxConsulted: Int = AgentLedgerSettings.DEFAULT_MAX_CONSULTED,
    val maxCites: Int = AgentLedgerSettings.DEFAULT_MAX_CITES,
    val abandonInterval: Duration = Duration.ofMinutes(DEFAULT_ABANDON_MINUTES),
) {
    fun ledger(): AgentLedgerSettings = AgentLedgerSettings(runTimeout, maxConsulted, maxCites)

    companion object {
        const val DEFAULT_ABANDON_MINUTES = 5L
    }

    data class RateLimit(
        val requestsPerMinute: Int = 120,
        val burst: Int = 30,
    )
}
