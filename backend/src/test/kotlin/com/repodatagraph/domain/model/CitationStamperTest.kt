package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * A citation is stamped with the cited node's provenance as it stood when the decision was recorded
 * (#78 FR2), so a later reader can tell what the agent saw rather than what the graph says now.
 */
class CitationStamperTest {
    private val observed = Instant.parse("2026-11-30T09:00:00Z")

    @Test
    fun `the confidence, observation and end the node held are kept with the query that found it`() {
        val provenance =
            Provenance(
                sourceSystem = "github",
                ingestedAt = observed,
                observedAt = observed,
                confidence = 0.95,
                validFrom = observed,
                validTo = Instant.parse("2026-12-31T00:00:00Z"),
            )

        val citation = CitationStamper.stamp("Repository:github.com/acme/shared-lib", "blastRadius", provenance)

        assertEquals(
            DecisionCitation("Repository:github.com/acme/shared-lib", "blastRadius", 0.95, observed, Instant.parse("2026-12-31T00:00:00Z")),
            citation,
        )
    }

    @Test
    fun `a node never observed by its source was seen when it was ingested`() {
        val provenance = Provenance(sourceSystem = "manual", ingestedAt = observed, validFrom = observed)

        val citation = CitationStamper.stamp("Team:payments-team", null, provenance)

        assertEquals(observed, citation.observedAtSeen)
        assertEquals(1.0, citation.confidenceSeen)
        assertNull(citation.query)
        assertNull(citation.validToSeen)
    }

    @Test
    fun `a blank query is no query`() {
        val provenance = Provenance(sourceSystem = "manual", ingestedAt = observed, validFrom = observed)

        assertNull(CitationStamper.stamp("Team:t", "  ", provenance).query)
    }
}
