package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What a node naming a decision says came of it (#78 FR4), by its type and its own status. */
class OutcomeKindMapperTest {
    @Test
    fun `a deployment succeeded or failed`() {
        assertEquals(OutcomeKind.DEPLOYMENT_SUCCEEDED, OutcomeKindMapper.of("Deployment", mapOf("status" to "SUCCESS")))
        assertEquals(OutcomeKind.DEPLOYMENT_FAILED, OutcomeKindMapper.of("Deployment", mapOf("status" to "FAILED")))
        assertEquals(OutcomeKind.DEPLOYMENT_FAILED, OutcomeKindMapper.of("Deployment", mapOf("status" to "failure")))
        assertNull(OutcomeKindMapper.of("Deployment", mapOf("status" to "IN_PROGRESS")), "nothing came of it yet")
    }

    @Test
    fun `a pull request was opened, merged or closed`() {
        assertEquals(OutcomeKind.PR_OPENED, OutcomeKindMapper.of("PullRequest", mapOf("state" to "open")))
        assertEquals(OutcomeKind.PR_MERGED, OutcomeKindMapper.of("PullRequest", mapOf("state" to "merged")))
        assertEquals(
            OutcomeKind.PR_MERGED,
            OutcomeKindMapper.of(
                "PullRequest",
                mapOf(
                    "state" to "closed",
                    "mergedAt" to "2026-12-01T10:00:00Z",
                ),
            ),
        )
        assertEquals(OutcomeKind.PR_CLOSED, OutcomeKindMapper.of("PullRequest", mapOf("state" to "closed")))
        assertEquals(OutcomeKind.PR_OPENED, OutcomeKindMapper.of("PullRequest", emptyMap()))
    }

    @Test
    fun `an incident was opened, and a proposal accepted or rejected`() {
        assertEquals(OutcomeKind.INCIDENT_OPENED, OutcomeKindMapper.of("Incident", mapOf("state" to "Resolved")))
        assertEquals(OutcomeKind.PROPOSAL_ACCEPTED, OutcomeKindMapper.of("Proposal", mapOf("status" to "accepted")))
        assertEquals(OutcomeKind.PROPOSAL_REJECTED, OutcomeKindMapper.of("Proposal", mapOf("status" to "rejected")))
        assertNull(OutcomeKindMapper.of("Proposal", mapOf("status" to "pending")))
    }

    @Test
    fun `any other type is no outcome`() {
        assertNull(OutcomeKindMapper.of("Repository", mapOf("status" to "SUCCESS")))
    }

    @Test
    fun `the wire names are the issue's`() {
        assertEquals(
            listOf(
                "deployment.succeeded",
                "deployment.failed",
                "pr.opened",
                "pr.merged",
                "pr.closed",
                "incident.opened",
                "proposal.accepted",
                "proposal.rejected",
            ),
            OutcomeKind.entries.map { it.wireName },
        )
    }
}
