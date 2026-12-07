package com.repodatagraph.acceptance.support

import com.repodatagraph.support.TestPrincipalConfig
import io.cucumber.spring.ScenarioScope
import org.springframework.stereotype.Component

/**
 * The agents a scenario registered (#31, #97), and the roles each was given, so every step that acts
 * as one presents the same token: a client-credentials token as RFC 9068 shapes it, whose subject is
 * the client id, which the API takes for a service principal's ([TestPrincipalConfig.tokenWith]).
 */
@Component
@ScenarioScope
class AgentWorld {
    private val roles = mutableMapOf<String, List<String>>()

    fun giveRole(
        agent: String,
        role: String,
    ) {
        roles[agent] = roles[agent].orEmpty() + role
    }

    /** The Authorization header [agent] sends: graph:read, and its roles where it was given any. */
    fun authorization(agent: String): String {
        val claims = mutableMapOf<String, Any?>("sub" to agent, "azp" to agent, "scope" to "graph:read")
        roles[agent]?.let { claims["sdlc_roles"] = it }
        return TestPrincipalConfig.authorizationWith(claims)
    }

    /** The Authorization header of a user with these scopes and roles, as the policy steps mint one. */
    fun user(
        subject: String,
        scopes: String,
        roles: String? = null,
    ): String {
        val claims = mutableMapOf<String, Any?>("sub" to subject, "scope" to scopes)
        roles?.let { claims["sdlc_roles"] = it.split(",").map(String::trim) }
        return TestPrincipalConfig.authorizationWith(claims)
    }
}
