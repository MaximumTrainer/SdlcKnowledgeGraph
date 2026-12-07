package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * What a proposal is about (#74, FR4): a node's derived key, or an edge's type and both ends, so two
 * proposals of the same fact - whoever made them and however they spelled it - meet on one key, and
 * a rejection holds against the next proposal of it.
 */
class TargetKeyTest {
    private val payments = NodeKey("Repository", "github.com/acme/payments")
    private val sharedLib = NodeKey("Repository", "github.com/acme/shared-lib")

    @Test
    fun `a node's target is its id, Type and derived key`() {
        assertEquals("Repository:github.com/acme/payments", TargetKey.node(payments))
    }

    @Test
    fun `an edge's target is its triple, written as the agent-actions policy writes an edge id`() {
        assertEquals(
            "DEPENDS_ON:Repository:github.com/acme/payments>Repository:github.com/acme/shared-lib",
            TargetKey.edge("DEPENDS_ON", payments, sharedLib),
        )
    }

    @Test
    fun `an edge's direction and type are part of what it is`() {
        assertNotEquals(TargetKey.edge("DEPENDS_ON", payments, sharedLib), TargetKey.edge("DEPENDS_ON", sharedLib, payments))
        assertNotEquals(TargetKey.edge("DEPENDS_ON", payments, sharedLib), TargetKey.edge("RELATES_TO_CI", payments, sharedLib))
    }

    @Test
    fun `a proposal's source names the agent or service that made it, and a person's word is manual`() {
        assertEquals("agent:copilot", Proposal.sourceSystemOf("agent", "copilot"))
        assertEquals("service:github-connector", Proposal.sourceSystemOf("service", "github-connector"))
        assertEquals("manual", Proposal.sourceSystemOf("user", "alice"))
    }
}
