package com.repodatagraph.application.contextpack

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.ProvenanceSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * How a pack around anchors is ranked (#79, FR3; docs/adr/0022):
 * `0.4/(1+d) + 0.3·confidence + 0.1·recency + 0.2·typeWeight`, rounded to four places, anchors first,
 * a tie broken by type and then key so the order is total.
 */
class RankingTest {
    private val at = Instant.parse("2026-09-30T00:00:00Z")
    private val relevance = Relevance()

    @Test
    fun `the score is the weighted sum the ADR states, rounded to four places`() {
        // 0.4/2 + 0.3*0.95 + 0.1*(1 - 29/365) + 0.2*1.0 = 0.2 + 0.285 + 0.092055 + 0.2
        assertEquals(0.7771, relevance.score("Team", 1, 0.95, Instant.parse("2026-09-01T00:00:00Z"), at))
        // 0.4/3 + 0.3*0.5 + 0 + 0.2*0.3: an undated fact has no recency, an unweighted type 0.3
        assertEquals(0.3433, relevance.score("Library", 2, 0.5, null, at))
    }

    @Test
    fun `the weights and the type weights are configuration`() {
        val custom =
            Relevance(
                ContextPackProperties(weights = ContextPackProperties.Weights(1.0, 0.0, 0.0, 0.0), typeWeights = mapOf("library" to 1.0)),
            )

        assertEquals(0.5, custom.score("Library", 1, 0.1, null, at))
        assertEquals(1.0, custom.typeWeight("LIBRARY"), "a type is weighed whatever its case")
    }

    @Test
    fun `recency falls from 1 today to 0 a year on, and a fact seen later than asked for counts as today`() {
        assertEquals(1.0, Relevance.recency(at, at))
        assertEquals(1.0, Relevance.recency(at.plusSeconds(86_400), at))
        assertEquals(0.5, Relevance.recency(at.minusSeconds(182L * 86_400 + 43_200), at), 0.002)
        assertEquals(0.0, Relevance.recency(at.minusSeconds(400L * 86_400), at))
    }

    @Test
    fun `anchors come first, then the most relevant, a tie broken by type and then key`() {
        val ranked =
            listOf(
                node("Team:b", 0.5),
                node("Service:z", 0.5),
                node("Team:a", 0.5),
                node("Repository:x", 0.9),
                node("Repository:anchor", 0.1, anchor = true),
            ).sortedWith(Relevance.ORDER)

        assertEquals(listOf("Repository:anchor", "Repository:x", "Service:z", "Team:a", "Team:b"), ranked.map { it.node.id })
    }

    private fun node(
        id: String,
        relevance: Double,
        anchor: Boolean = false,
    ): PackNode {
        val seen = Instant.parse("2026-09-01T00:00:00Z")
        return PackNode(
            node = GraphNode(NodeKey.parse(id), emptyMap(), Provenance("github", ingestedAt = seen, validFrom = seen)),
            label = id,
            distance = 1,
            confidence = 1.0,
            inferred = false,
            score = 0.0,
            tier = EnvironmentTier.OTHER,
            via = emptyList(),
            provenance = ProvenanceSummary("github", seen, 1.0, inferred = false, stale = false),
            relevance = relevance,
            anchor = anchor,
        )
    }
}
