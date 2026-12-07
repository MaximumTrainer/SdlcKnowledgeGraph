package com.repodatagraph.application.contextpack

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.exception.PolicyDeniedException
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.security.MessageDigest

/**
 * The policy decides before the budget does (#79, FR9; ADR-0020): a node the caller may not see is
 * never a candidate, so it costs no budget, is never a stub and nothing is reached through it; it is
 * counted, and only counted, in the manifest. A property the policy redacts is gone before anything
 * is written, and the pack says which.
 */
class PolicyBeforeBudgetTest {
    private val graph =
        PackFixtures.payments().apply {
            val principal = node("ServicePrincipal:deploy-bot", mapOf("name" to "deploy-bot", "clientId" to "c-1"))
            val beyond = service("secret-backend")
            edge("DEPENDS_ON", nodes.getValue(PackFixtures.PAYMENTS), principal, mapOf("kind" to "api"))
            edge("DEPENDS_ON", principal, beyond, mapOf("kind" to "api"))
            hiddenTypes += "ServicePrincipal"
            redactions["Team"] = listOf("email")
        }

    /** ServicePrincipal is the registry's own record, so a pack reaches it only when it is asked for by type. */
    private val types = setOf("Repository", "Team", "Service", "ServicePrincipal")

    private fun request(
        budget: PackBudget = PackBudget(maxTokens = 2000),
        include: PackInclude = PackInclude(stubs = true),
    ) = PackRequest(
        PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 2, nodeTypes = types),
        budget,
        0.5,
        include,
        PackFormat.MARKDOWN,
    )

    @Test
    fun `a hidden node is counted as removed by policy, and never named, cited, stubbed or walked through`() {
        val pack = graph.render(request())

        assertFalse("deploy-bot" in pack.body, pack.body)
        assertFalse("secret-backend" in pack.body, "nothing is reached by way of what the caller may not see")
        assertEquals(1, pack.manifest.excluded.byPolicy)
        assertTrue(
            pack.manifest.citations.values
                .none { "ServicePrincipal" in it.id || "ServicePrincipal" in it.to.orEmpty() },
        )
        assertTrue("1 removed by policy" in pack.body, pack.body)
    }

    @Test
    fun `a hidden node costs no budget - the pack holds what it would hold without it`() {
        val tight = PackBudget(maxNodes = 3)
        val withHidden = graph.render(request(tight, PackInclude()))
        val without = PackFixtures.payments().apply { redactions["Team"] = listOf("email") }.render(request(tight, PackInclude()))

        assertEquals(without.manifest.citations, withHidden.manifest.citations)
        assertEquals(without.manifest.excluded.overBudgetCount, withHidden.manifest.excluded.overBudgetCount)
    }

    @Test
    fun `a redacted property is gone before the pack is written, and the node says it was taken out`() {
        val pack = graph.render(request())

        assertFalse("payments-team@acme.example" in pack.body)
        assertTrue("- redacted: email" in pack.body, pack.body)
        assertFalse(graph.render(request().copy(format = PackFormat.JSON)).body.contains("@acme.example"))
        assertFalse(graph.render(request().copy(format = PackFormat.JSONLD)).body.contains("@acme.example"))
    }

    @Test
    fun `every candidate is put to the policy before anything is ranked`() {
        graph.render(request())

        assertTrue(graph.filtered.flatten().contains("ServicePrincipal:deploy-bot"))
    }

    @Test
    fun `an anchor the caller may not see is refused as the policy refuses a read of it`() {
        val refused =
            assertThrows<PolicyDeniedException> {
                graph.render(request().copy(selection = PackSelection.Anchors(listOf("ServicePrincipal:deploy-bot"), nodeTypes = types)))
            }

        assertEquals("sensitivity", refused.policy)
    }

    @Test
    fun `the start of a template the caller may not see is refused the same way`() {
        graph.hiddenTypes += "Repository"

        assertThrows<PolicyDeniedException> {
            graph.render(
                request().copy(
                    selection = PackSelection.Template(NodeKey.parse(PackFixtures.PAYMENTS), "change-impact"),
                ),
            )
        }
    }

    @Test
    fun `a budget above the instance's cap is refused naming the field, before the graph is read`() {
        val refused = assertThrows<InvalidQueryParameterException> { graph.render(request(PackBudget(maxTokens = 50_000))) }
        assertEquals("budget.maxTokens", refused.field)
        assertTrue(graph.filtered.isEmpty())

        val bytes = assertThrows<InvalidQueryParameterException> { graph.render(request(PackBudget(maxBytes = 70_000))) }
        assertEquals("budget.maxBytes", bytes.field)
    }

    @Test
    fun `the manifest the header carries holds the policy revision, the sources' lag, the moment and the body's hash`() {
        val pack = graph.render(request())
        val manifest = pack.manifest

        assertEquals("sdlc-authz-test", manifest.policyRevision)
        assertEquals(mapOf("github" to 90L), manifest.freshness)
        assertEquals(graph.now, manifest.generatedAt)
        val sha =
            MessageDigest.getInstance("SHA-256").digest(pack.body.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(sha, manifest.packHash)
        assertFalse(graph.now.toString() in pack.body, "nothing in the body depends on the moment")
    }
}
