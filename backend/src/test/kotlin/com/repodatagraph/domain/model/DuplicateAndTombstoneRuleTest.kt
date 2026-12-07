package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/**
 * Whether a proposal may join the queue (#74, FR4, FR5), as a pure rule over what is already known
 * about its target: a pending proposal of it, the latest rejection of it, and the fact as the graph
 * holds it. The queue never holds two proposals of one fact; a rejection is kept for the TTL so the
 * same agent does not make it again; and new evidence, with force, may reopen it.
 */
class DuplicateAndTombstoneRuleTest {
    private val now = Instant.parse("2026-12-07T10:00:00Z")
    private val ttl = Duration.ofDays(90)

    private fun proposal(
        id: String,
        status: ProposalStatus,
        decidedAt: Instant? = null,
        evidence: List<String> = listOf("build.gradle.kts:42"),
        reason: String? = null,
    ) = Proposal(
        id = id,
        kind = ProposalKind.EDGE,
        payload = ProposalPayload("DEPENDS_ON", mapOf("kind" to "library"), "Repository:a", "Repository:b"),
        status = status,
        targetKey = "DEPENDS_ON:Repository:a>Repository:b",
        proposedBy = "copilot",
        proposedByKind = "agent",
        confidence = 0.9,
        rationale = null,
        evidence = evidence,
        createdAt = now.minus(Duration.ofDays(1)),
        decidedAt = decidedAt,
        reason = reason,
    )

    private fun verdict(
        pending: Proposal? = null,
        rejected: Proposal? = null,
        asserted: Asserted? = null,
        evidence: List<String> = listOf("build.gradle.kts:42"),
        force: Boolean = false,
    ) = ProposalRules.verdict(pending, rejected, asserted, evidence, force, now, ttl)

    @Test
    fun `a fact nobody proposed or stated is a new proposal to create it`() {
        assertEquals(ProposalVerdict.Create(ProposalOp.CREATE, null), verdict())
    }

    @Test
    fun `a pending proposal of the same fact, from any proposer, is named instead`() {
        assertEquals(ProposalVerdict.Exists("first"), verdict(pending = proposal("first", ProposalStatus.PENDING)))
    }

    @Test
    fun `a pending proposal wins even with force, since the queue already holds the fact`() {
        assertEquals(ProposalVerdict.Exists("first"), verdict(pending = proposal("first", ProposalStatus.PENDING), force = true))
    }

    @Test
    fun `a rejection inside the TTL is a tombstone, naming the rejection and its reason`() {
        val rejected = proposal("old", ProposalStatus.REJECTED, now.minus(Duration.ofDays(89)), reason = "vendored")

        assertEquals(ProposalVerdict.PreviouslyRejected("old", "vendored"), verdict(rejected = rejected))
    }

    @Test
    fun `a rejection older than the TTL no longer holds`() {
        val rejected = proposal("old", ProposalStatus.REJECTED, now.minus(Duration.ofDays(91)), reason = "vendored")

        assertEquals(ProposalVerdict.Create(ProposalOp.CREATE, null), verdict(rejected = rejected))
    }

    @Test
    fun `force with the same evidence, in any order, does not reopen a rejection`() {
        val rejected =
            proposal("old", ProposalStatus.REJECTED, now.minus(Duration.ofDays(1)), evidence = listOf("a", "b"), reason = "vendored")

        assertEquals(
            ProposalVerdict.PreviouslyRejected("old", "vendored"),
            verdict(rejected = rejected, evidence = listOf("b", "a", "a"), force = true),
        )
    }

    @Test
    fun `force with different evidence reopens it, superseding the rejection`() {
        val rejected = proposal("old", ProposalStatus.REJECTED, now.minus(Duration.ofDays(1)), reason = "vendored")

        assertEquals(
            ProposalVerdict.Create(ProposalOp.CREATE, "old"),
            verdict(rejected = rejected, evidence = listOf("settings.gradle.kts includeBuild"), force = true),
        )
    }

    @Test
    fun `different evidence without force is still refused`() {
        val rejected = proposal("old", ProposalStatus.REJECTED, now.minus(Duration.ofDays(1)), reason = "vendored")

        assertEquals(
            ProposalVerdict.PreviouslyRejected("old", "vendored"),
            verdict(rejected = rejected, evidence = listOf("settings.gradle.kts includeBuild")),
        )
    }

    @Test
    fun `a fact the graph already holds unchanged is already asserted`() {
        assertEquals(ProposalVerdict.AlreadyAsserted("Repository:a"), verdict(asserted = Asserted("Repository:a", changes = false)))
    }

    @Test
    fun `a proposal that changes a property of a held fact is an update`() {
        assertEquals(ProposalVerdict.Create(ProposalOp.UPDATE, null), verdict(asserted = Asserted("Repository:a", changes = true)))
    }

    @Test
    fun `a reopened rejection of a fact the graph now holds is still judged against it`() {
        val rejected = proposal("old", ProposalStatus.REJECTED, now.minus(Duration.ofDays(1)))

        assertEquals(
            ProposalVerdict.AlreadyAsserted("Repository:a"),
            verdict(rejected = rejected, asserted = Asserted("Repository:a", changes = false), evidence = listOf("new"), force = true),
        )
        assertEquals(
            ProposalVerdict.Create(ProposalOp.UPDATE, "old"),
            verdict(rejected = rejected, asserted = Asserted("Repository:a", changes = true), evidence = listOf("new"), force = true),
        )
    }
}
