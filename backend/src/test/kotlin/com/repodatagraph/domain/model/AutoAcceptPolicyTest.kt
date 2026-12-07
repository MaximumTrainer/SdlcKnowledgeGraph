package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * When a proposal may land without a curator (#74, FR8): only where an operator turned it on, at or
 * above the confidence they set, and only from a proposer they named. Off by default, and a named
 * list is required, so no agent is trusted by omission.
 */
class AutoAcceptPolicyTest {
    private fun proposal(
        confidence: Double,
        proposedBy: String = "copilot",
        kind: String = "agent",
    ) = Proposal(
        id = "p",
        kind = ProposalKind.NODE,
        payload = ProposalPayload("Team", mapOf("name" to "payments")),
        status = ProposalStatus.PENDING,
        targetKey = "Team:payments",
        proposedBy = proposedBy,
        proposedByKind = kind,
        confidence = confidence,
        rationale = null,
        evidence = emptyList(),
        createdAt = Instant.EPOCH,
    )

    @Test
    fun `off by default, however sure the agent is`() {
        assertFalse(AutoAcceptPolicy().applies(proposal(0.99)))
    }

    @Test
    fun `on, a named agent at or above the threshold lands`() {
        val policy = AutoAcceptPolicy(enabled = true, minConfidence = 0.98, allowedSubjects = setOf("agent:copilot"))

        assertTrue(policy.applies(proposal(0.98)))
        assertTrue(policy.applies(proposal(0.99)))
    }

    @Test
    fun `a proposer may be named by its id alone`() {
        assertTrue(AutoAcceptPolicy(enabled = true, allowedSubjects = setOf("copilot")).applies(proposal(0.99)))
    }

    @Test
    fun `below the threshold it waits for a curator`() {
        assertFalse(AutoAcceptPolicy(enabled = true, minConfidence = 0.98, allowedSubjects = setOf("copilot")).applies(proposal(0.97)))
    }

    @Test
    fun `a proposer nobody named waits, and an empty list names nobody`() {
        assertFalse(AutoAcceptPolicy(enabled = true, allowedSubjects = setOf("agent:copilot")).applies(proposal(0.99, "other-bot")))
        assertFalse(AutoAcceptPolicy(enabled = true).applies(proposal(0.99)))
    }

    @Test
    fun `naming the source of one kind does not admit another kind with the same id`() {
        val policy = AutoAcceptPolicy(enabled = true, allowedSubjects = setOf("agent:copilot"))

        assertFalse(policy.applies(proposal(0.99, kind = "service")))
    }
}
