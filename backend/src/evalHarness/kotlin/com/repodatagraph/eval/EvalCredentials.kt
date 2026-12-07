package com.repodatagraph.eval

/**
 * The token claims a subject asks with (#32 FR2), for a suite to mint a token from. An agent or a
 * service presents a client-credentials token whose subject and `azp` are its registered name; a
 * user presents its own subject. Both hold `graph:read` only, and their roles where the question gives
 * any; an agent with none is judged by its scopes alone.
 */
object EvalCredentials {
    private const val SCOPES = "graph:read"
    private const val ROLES_CLAIM = "sdlc_roles"

    fun claims(subject: EvalSubject): Map<String, Any?> {
        val claims = mutableMapOf<String, Any?>("sub" to subject.principal, "scope" to SCOPES)
        if (!subject.isPerson) claims["azp"] = subject.principal
        if (subject.roles.isNotEmpty()) claims[ROLES_CLAIM] = subject.roles
        return claims
    }
}
