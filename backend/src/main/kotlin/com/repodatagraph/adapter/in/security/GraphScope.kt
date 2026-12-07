package com.repodatagraph.adapter.`in`.security

/**
 * The OAuth 2 scopes that decide what a principal may do to the graph (#116, ADR-0005): one to read
 * it, one to change it, and one to administer it as a whole (#33). Deliberately coarse. A write naming a source system other than `manual`
 * also needs that source's `graph:write:<source>` ([SourceScopes], #117), and anything finer than
 * that is policy (#95), not scopes.
 */
enum class GraphScope(
    val value: String,
) {
    READ("graph:read"),
    WRITE("graph:write"),

    /**
     * Administering the graph's data as a whole (#33): applying ontology migrations and running the
     * archive, each of which changes every node it touches. Held with graph:write, never instead.
     */
    ADMIN("graph:admin"),
}

/** What a request must present, as [ScopePolicy] declares it for the request's route family. */
sealed interface RouteRequirement {
    /** Every one of [scopes]. */
    data class Scopes(
        val scopes: Set<GraphScope>,
    ) : RouteRequirement

    /** Whatever the operations in the GraphQL document need ([GraphQlScopes]). */
    data object ByGraphQlOperation : RouteRequirement

    /**
     * Whatever the persisted query the request names needs (#31): `graph:read`, since a persisted
     * query is only ever a query, and the policy's decision on its document.
     */
    data object ByPersistedQuery : RouteRequirement

    /** No graph scope: the route is on the public allowlist, for [reason]. */
    data class Public(
        val reason: String,
    ) : RouteRequirement
}
