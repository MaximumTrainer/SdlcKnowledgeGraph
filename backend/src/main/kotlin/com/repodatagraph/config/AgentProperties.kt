package com.repodatagraph.config

import org.springframework.boot.context.properties.ConfigurationProperties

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
 */
@ConfigurationProperties(prefix = "sdlc.agents")
data class AgentProperties(
    val maxDepth: Int = 8,
    val maxComplexity: Int = 500,
    val maxResults: Int = 200,
    val rateLimit: RateLimit = RateLimit(),
    val mcpEnabled: Boolean = true,
) {
    data class RateLimit(
        val requestsPerMinute: Int = 120,
        val burst: Int = 30,
    )
}
