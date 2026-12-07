package com.repodatagraph.application.contextpack

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.exception.AnchorsNotFoundException
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.model.AffectedNode
import com.repodatagraph.domain.model.Direction
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PathStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

/**
 * What a pack around anchors chooses from (#79, FR2): the union of each anchor's neighbourhood
 * within its depth, in its direction and along the types asked for, the impact of each anchor when
 * asked, cut at the confidence asked for, and every anchor found or every one missing named.
 */
class CandidateSelectorTest {
    private val graph = PackFixtures.payments()

    private fun ids(
        selection: PackSelection.Anchors,
        minConfidence: Double = 0.0,
    ): List<String> =
        graph
            .render(PackRequest(selection, PackBudget(maxNodes = 500), minConfidence, format = PackFormat.MARKDOWN))
            .manifest.citations.values
            .filter { it.type == null }
            .map { it.id }

    @Test
    fun `the candidates are the union of each anchor's neighbourhood, every anchor first`() {
        val found = ids(PackSelection.Anchors(listOf("Repository:github.com/acme/ledger", "Team:platform"), depth = 1))

        assertEquals(listOf("Repository:github.com/acme/ledger", "Team:platform"), found.take(2))
        assertEquals(
            setOf("Repository:github.com/acme/payments", "Repository:github.com/acme/shared-lib"),
            found.drop(2).toSet(),
        )
    }

    @Test
    fun `depth bounds the walk`() {
        assertFalse("Service:checkout" in ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1)))
        assertTrue("Service:checkout" in ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 2)))
    }

    @Test
    fun `direction out walks only the edges an anchor leaves`() {
        val found = ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1, direction = Direction.OUTGOING))

        assertTrue("Team:payments-team" in found)
        assertFalse("Repository:github.com/acme/web" in found, "web depends on payments; that edge does not leave it")
    }

    @Test
    fun `edge and node types narrow the walk`() {
        val owners = ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 2, edgeTypes = setOf("OWNED_BY")))
        assertEquals(setOf(PackFixtures.PAYMENTS, "Team:payments-team", "Service:payments-api"), owners.toSet())

        val services = ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1, nodeTypes = setOf("Service")))
        assertEquals(setOf(PackFixtures.PAYMENTS, "Service:payments-api"), services.toSet())
    }

    @Test
    fun `a node whose best path is less sure than asked is left out, and counted`() {
        val selection = PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1)
        assertTrue("Repository:github.com/acme/ledger" in ids(selection, 0.0))
        assertFalse("Repository:github.com/acme/ledger" in ids(selection, 0.5))

        val pack = graph.render(PackRequest(selection, PackBudget(maxNodes = 500), 0.5, format = PackFormat.MARKDOWN))
        assertEquals(1, pack.manifest.excluded.belowConfidence)
    }

    @Test
    fun `includeImpact adds what a change to an anchor reaches`() {
        val far = graph.service("settlement")
        graph.impacts[PackFixtures.PAYMENTS] =
            listOf(AffectedNode(far, 3, 0.9, true, listOf(PathStep("DEPENDS_ON", "Service:x", far.id, 0.9, true))))

        val found = ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1, includeImpact = true))

        assertTrue("Service:settlement" in found, found.toString())
    }

    @Test
    fun `includeImpact cannot be read as of an instant`() {
        val refused =
            assertThrows<InvalidQueryParameterException> {
                graph.render(
                    PackRequest(
                        PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), includeImpact = true),
                        PackBudget(maxNodes = 5),
                        asOf = Instant.parse("2026-09-02T00:00:00Z"),
                    ),
                )
            }
        assertEquals("includeImpact", refused.field)
    }

    @Test
    fun `an anchor may be any identifier the resolver reads`() {
        assertEquals(PackFixtures.PAYMENTS, ids(PackSelection.Anchors(listOf("github.com/acme/payments"), depth = 1)).first())
    }

    @Test
    fun `every anchor the graph does not hold is named`() {
        val missing =
            assertThrows<AnchorsNotFoundException> {
                ids(PackSelection.Anchors(listOf(PackFixtures.PAYMENTS, "Repository:github.com/acme/nope", "nothing-at-all")))
            }

        assertEquals(listOf("Repository:github.com/acme/nope", "nothing-at-all"), missing.missing)
    }

    @Test
    fun `past the candidate limit the walk stops, keeps the nearest, and says so`() {
        val limited = PackFixtures.payments(PackGraph(ContextPackProperties(candidateLimit = 3)))

        val pack =
            limited.render(
                PackRequest(
                    PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 2),
                    PackBudget(maxNodes = 500),
                    0.0,
                    format = PackFormat.MARKDOWN,
                ),
            )

        assertTrue(pack.manifest.excluded.truncatedCandidates)
        assertEquals(3, pack.manifest.candidates)
        assertTrue("candidates cut at the walk's limit" in pack.body)
    }
}
