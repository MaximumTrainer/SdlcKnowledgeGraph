package com.repodatagraph.application.contextpack

import java.time.Instant

/**
 * The graph the golden packs are rendered from (#79, FR8): a payments repository, its team, what it
 * depends on and what depends on it, one dependency too unsure to keep, one fact a year old and one
 * that has ended. The same facts every time, so the same packs every time.
 */
object PackFixtures {
    const val PAYMENTS = "Repository:github.com/acme/payments"

    fun payments(graph: PackGraph = PackGraph()): PackGraph {
        with(graph) {
            val payments = repository("payments")
            val team = team("payments-team")
            val platform = team("platform")
            val shared = repository("shared-lib")
            val web = repository("web")
            val ledger = repository("ledger")
            val legacy = repository("legacy-billing")
            val api = service("payments-api")
            val checkout = service("checkout", tier = "silver")

            edge("OWNED_BY", payments, team, mapOf("pathPatterns" to listOf("*")))
            edge("OWNED_BY", shared, platform)
            edge("OWNED_BY", api, team)
            edge(
                "DEPENDS_ON",
                payments,
                shared,
                mapOf("kind" to "library", "manifest" to "build.gradle.kts", "version" to "^3.5.0"),
                provenance(confidence = 0.95),
            )
            edge("DEPENDS_ON", web, payments, mapOf("kind" to "api"), provenance(confidence = 0.8))
            edge("DEPENDS_ON", payments, ledger, mapOf("kind" to "data"), provenance(confidence = 0.4))
            edge(
                "DEPENDS_ON",
                payments,
                legacy,
                mapOf("kind" to "api"),
                provenance(observedAt = Instant.parse("2025-06-01T00:00:00Z"), validTo = Instant.parse("2026-09-05T00:00:00Z")),
            )
            edge("DEPENDS_ON", api, payments, mapOf("kind" to "library", "manifest" to "services/api/build.gradle.kts"))
            edge("DEPENDS_ON", checkout, api, mapOf("kind" to "api"), provenance(confidence = 0.9))
        }
        return graph
    }
}
