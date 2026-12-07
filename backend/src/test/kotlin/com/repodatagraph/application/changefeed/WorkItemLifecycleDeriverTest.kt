package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.ChangeCarried
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.DeploymentSnapshot
import com.repodatagraph.domain.model.DerivedEventId
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.LineageStatus
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.WorkItemState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The derivation (#89): what one deployment says about the work items it carries, compared with the
 * deployment before it of the same artifact family to the same environment, and a work item's state
 * in each environment computed by the same comparison.
 */
class WorkItemLifecycleDeriverTest {
    private val deriver = WorkItemLifecycleDeriver()
    private val at = Instant.parse("2026-09-13T11:00:00Z")
    private val task = "chorus://task/01JABC"
    private val other = "chorus://task/01JXYZ"

    private val implementsTask = ChangeCarried("Change:github.com/acme/payments@a1b2c3", "a1b2c3", setOf(task))
    private val unrelated = ChangeCarried("Change:github.com/acme/payments@f00dfeed", "f00dfeed", emptySet())
    private val implementsOther = ChangeCarried("Change:github.com/acme/payments@0ther", "0ther", setOf(other))

    private val pipeline =
        Provenance(
            sourceSystem = "github-actions",
            sourceId = "https://github.com/acme/payments/actions/runs/7",
            ingestedAt = at,
            validFrom = at,
            syncRunId = "run-7",
        )

    private fun deployment(
        version: String,
        minutes: Long = 0,
        status: String = "SUCCESS",
        environment: String = "production",
        tier: EnvironmentTier = EnvironmentTier.PRODUCTION,
        lineage: LineageStatus = LineageStatus.KNOWN,
        changes: List<ChangeCarried> = emptyList(),
        provenance: Provenance? = pipeline,
    ) = DeploymentSnapshot(
        id = "Deployment:acme/payments:$version#$environment#${1789297200 + minutes * 60}",
        status = status,
        deployedAt = at.plusSeconds(minutes * 60),
        environmentKey = environment,
        environmentTier = tier,
        family = "ghcr.io/acme/payments",
        lineage = lineage,
        changes = changes,
        provenance = provenance,
    )

    @Test
    fun `the first successful deployment carrying a change makes its work items live`() {
        val first = deployment("1.4.0", changes = listOf(implementsTask, unrelated))

        val events = deriver.derive(first, previous = null, causedBy = 12)

        val live = events.single()
        assertEquals(ChangeOp.WORK_ITEM_LIVE, live.op)
        assertEquals("ExternalWorkItem", live.targetType)
        assertEquals(task, live.targetKey)
        assertEquals(task, live.facts.workItemUri)
        assertEquals("a1b2c3", live.facts.changeSha)
        assertEquals(first.id, live.facts.deploymentId)
        assertEquals("production", live.facts.environmentKey)
        assertEquals("production", live.facts.environmentTier)
        assertEquals("SUCCESS", live.facts.status)
        assertEquals(first.deployedAt, live.facts.deployedAt)
        assertEquals("known", live.facts.lineage)
        assertEquals(12L, live.facts.causedBy)
        assertEquals(DerivedEventId.of("work_item.live", task, "a1b2c3", first.id), live.facts.eventId)
    }

    @Test
    fun `an event carries the provenance of the deployment that caused it`() {
        val live = deriver.derive(deployment("1.4.0", changes = listOf(implementsTask)), null, 1).single()

        assertEquals("github-actions", live.sourceSystem)
        assertEquals("run-7", live.syncRunId)
        assertEquals("https://github.com/acme/payments/actions/runs/7", live.facts.sourceId)
        assertEquals("system", live.subjectId)
        assertEquals("system", live.subjectKind)
    }

    @Test
    fun `a deployment written by a person is attributed to them`() {
        val manual = pipeline.copy(sourceSystem = "manual", syncRunId = null, writtenBy = "dan", principalType = "user")

        val live = deriver.derive(deployment("1.4.0", changes = listOf(implementsTask), provenance = manual), null, 1).single()

        assertEquals("dan", live.subjectId)
        assertEquals("user", live.subjectKind)
        assertEquals("manual", live.sourceSystem)
    }

    @Test
    fun `a change the previous deployment already carried is not live again`() {
        val previous = deployment("1.4.0", changes = listOf(implementsTask))
        val next = deployment("1.4.1", minutes = 10, changes = listOf(implementsTask, implementsOther))

        val events = deriver.derive(next, previous, 2)

        assertEquals(listOf(ChangeOp.WORK_ITEM_LIVE to other), events.map { it.op to it.targetKey })
    }

    @Test
    fun `a deployment that stops carrying a change the previous one carried regresses its work items`() {
        val live = deployment("1.4.0", changes = listOf(implementsTask))
        val rollback = deployment("1.3.0", minutes = 10, changes = listOf(unrelated))

        val events = deriver.derive(rollback, live, 3)

        val regressed = events.single()
        assertEquals(ChangeOp.WORK_ITEM_REGRESSED, regressed.op)
        assertEquals(task, regressed.facts.workItemUri)
        assertEquals("a1b2c3", regressed.facts.changeSha)
        assertEquals(rollback.id, regressed.facts.deploymentId)
        assertEquals(DerivedEventId.of("work_item.regressed", task, "a1b2c3", rollback.id), regressed.facts.eventId)
    }

    @Test
    fun `deploying a change again after a rollback makes it live again, under a new id`() {
        val first = deployment("1.4.0", changes = listOf(implementsTask))
        val rollback = deployment("1.3.0", minutes = 10, changes = listOf(unrelated))
        val again = deployment("1.4.0", minutes = 20, changes = listOf(implementsTask))

        val firstLive = deriver.derive(first, null, 1).single()
        val liveAgain = deriver.derive(again, rollback, 3).single()

        assertEquals(ChangeOp.WORK_ITEM_LIVE, liveAgain.op)
        assertEquals(again.id, liveAgain.facts.deploymentId)
        assertEquals(false, firstLive.facts.eventId == liveAgain.facts.eventId)
    }

    @Test
    fun `deriving the same deployment twice gives the same events, so the feed keeps one of each`() {
        val previous = deployment("1.3.0", changes = listOf(implementsOther))
        val next = deployment("1.4.0", minutes = 10, changes = listOf(implementsTask))

        assertEquals(
            deriver.derive(next, previous, 5).map { it.facts.eventId },
            deriver.derive(next, previous, 9).map { it.facts.eventId },
        )
    }

    @Test
    fun `a deployment whose lineage is unknown says so, and nothing about work items`() {
        val untraced = deployment("9.9.9", lineage = LineageStatus.UNKNOWN)

        val events = deriver.derive(untraced, deployment("1.4.0", changes = listOf(implementsTask)), 4)

        val unknown = events.single()
        assertEquals(ChangeOp.DEPLOYMENT_LINEAGE_UNKNOWN, unknown.op)
        assertEquals("Deployment", unknown.targetType)
        assertEquals("acme/payments:9.9.9#production#1789297200", unknown.targetKey)
        assertEquals("unknown", unknown.facts.lineage)
        assertNull(unknown.facts.workItemUri)
        assertEquals(DerivedEventId.of("deployment.lineage_unknown", null, null, untraced.id), unknown.facts.eventId)
    }

    @Test
    fun `a failed deployment names the work items it would have made live`() {
        val previous = deployment("1.4.0", environment = "staging", changes = listOf(implementsOther))
        val failed =
            deployment("1.5.0", minutes = 10, status = "FAILED", environment = "staging", changes = listOf(implementsOther, implementsTask))

        val events = deriver.derive(failed, previous, 6)

        val failure = events.single()
        assertEquals(ChangeOp.DEPLOYMENT_FAILED, failure.op)
        assertEquals("Deployment", failure.targetType)
        assertEquals(listOf(task), failure.facts.workItems)
        assertEquals("FAILED", failure.facts.status)
        assertEquals(DerivedEventId.of("deployment.failed", null, null, failed.id), failure.facts.eventId)
    }

    @Test
    fun `a failed deployment with no lineage is a failure carrying nothing known, and an unknown lineage`() {
        val failed = deployment("9.9.9", status = "FAILED", lineage = LineageStatus.UNKNOWN)

        val events = deriver.derive(failed, null, 7)

        assertEquals(listOf(ChangeOp.DEPLOYMENT_FAILED, ChangeOp.DEPLOYMENT_LINEAGE_UNKNOWN), events.map { it.op })
        assertEquals(emptyList<String>(), events.first().facts.workItems)
        assertEquals("unknown", events.first().facts.lineage)
    }

    @Test
    fun `a deployment that has not ended, or ended otherwise, says nothing yet`() {
        listOf("PENDING", "IN_PROGRESS", "ROLLED_BACK", "CANCELLED").forEach { status ->
            assertEquals(emptyList<Any>(), deriver.derive(deployment("1.4.0", status = status, changes = listOf(implementsTask)), null, 1))
        }
    }

    @Test
    fun `events come in a fixed order, so the same deployment always logs them the same way`() {
        val a = ChangeCarried("Change:r@aaa", "aaa", setOf("chorus://task/B", "chorus://task/A"))
        val b = ChangeCarried("Change:r@bbb", "bbb", setOf("chorus://task/A"))
        val previous = deployment("1.0.0", changes = listOf(implementsTask))

        val events = deriver.derive(deployment("2.0.0", minutes = 10, changes = listOf(b, a)), previous, 1)

        assertEquals(
            listOf(
                Triple(ChangeOp.WORK_ITEM_LIVE, "chorus://task/A", "aaa"),
                Triple(ChangeOp.WORK_ITEM_LIVE, "chorus://task/A", "bbb"),
                Triple(ChangeOp.WORK_ITEM_LIVE, "chorus://task/B", "aaa"),
                Triple(ChangeOp.WORK_ITEM_REGRESSED, task, "a1b2c3"),
            ),
            events.map { Triple(it.op, it.facts.workItemUri, it.facts.changeSha) },
        )
    }

    @Test
    fun `a work item is live where the latest successful deployment carries it`() {
        val history =
            listOf(
                deployment("1.3.0", changes = listOf(unrelated)),
                deployment("1.4.0", minutes = 10, changes = listOf(implementsTask)),
                deployment("1.4.1", minutes = 20, status = "FAILED", changes = listOf(unrelated)),
            )

        val status = deriver.status(task, history).single()

        assertEquals("production", status.environmentKey)
        assertEquals(EnvironmentTier.PRODUCTION, status.tier)
        assertEquals(WorkItemState.LIVE, status.state)
        assertEquals(history[1].id, status.deploymentId)
        assertEquals(history[1].deployedAt, status.deployedAt)
        assertEquals(listOf("a1b2c3"), status.changeShas)
    }

    @Test
    fun `a work item a later deployment stopped carrying is regressed`() {
        val history =
            listOf(
                deployment("1.4.0", changes = listOf(implementsTask)),
                deployment("1.3.0", minutes = 10, changes = listOf(unrelated)),
            )

        val status = deriver.status(task, history).single()

        assertEquals(WorkItemState.REGRESSED, status.state)
        assertEquals(history[1].id, status.deploymentId)
    }

    @Test
    fun `a work item is unknown where the latest successful deployment's lineage is`() {
        val history =
            listOf(
                deployment("1.4.0", changes = listOf(implementsTask)),
                deployment("9.9.9", minutes = 10, lineage = LineageStatus.UNKNOWN),
            )

        assertEquals(WorkItemState.UNKNOWN, deriver.status(task, history).single().state)
    }

    @Test
    fun `an environment its family reached without it, or only by failing, has never had it deployed`() {
        val history =
            listOf(
                deployment("1.3.0", changes = listOf(unrelated)),
                deployment(
                    "1.4.0",
                    minutes = 10,
                    status = "FAILED",
                    environment = "staging",
                    tier = EnvironmentTier.OTHER,
                    changes = listOf(implementsTask),
                ),
            )

        val statuses = deriver.status(task, history)

        assertEquals(listOf("production", "staging"), statuses.map { it.environmentKey })
        assertEquals(listOf(WorkItemState.NEVER_DEPLOYED, WorkItemState.NEVER_DEPLOYED), statuses.map { it.state })
        assertNull(statuses[1].deploymentId)
        assertEquals(emptyList<String>(), statuses[0].changeShas)
    }

    @Test
    fun `environments are listed most critical first, then by name`() {
        val history =
            listOf(
                deployment("1.4.0", environment = "dev", tier = EnvironmentTier.DEVELOPMENT, changes = listOf(implementsTask)),
                deployment("1.4.0", environment = "qa", tier = EnvironmentTier.OTHER, changes = listOf(implementsTask)),
                deployment("1.4.0", environment = "acceptance", tier = EnvironmentTier.OTHER, changes = listOf(implementsTask)),
                deployment("1.4.0", environment = "production", tier = EnvironmentTier.PRODUCTION, changes = listOf(implementsTask)),
            )

        assertEquals(listOf("production", "acceptance", "qa", "dev"), deriver.status(task, history).map { it.environmentKey })
    }

    @Test
    fun `the state follows deployment time, not the order the history was read in`() {
        val live = deployment("1.4.0", minutes = 10, changes = listOf(implementsTask))
        val older = deployment("1.3.0", changes = listOf(unrelated))

        assertEquals(WorkItemState.LIVE, deriver.status(task, listOf(live, older)).single().state)
    }

    @Test
    fun `where two families disagree, a regression wins over live, so a half-shipped work item is not called live`() {
        val payments = deployment("1.4.0", changes = listOf(implementsTask))
        val web =
            listOf(
                deployment(
                    "2.0.0",
                    changes = listOf(implementsTask),
                ).copy(id = "Deployment:acme/web:2.0.0#production#1", family = "ghcr.io/acme/web"),
                deployment(
                    "1.9.0",
                    minutes = 5,
                    changes = listOf(unrelated),
                ).copy(id = "Deployment:acme/web:1.9.0#production#2", family = "ghcr.io/acme/web"),
            )

        assertEquals(WorkItemState.REGRESSED, deriver.status(task, listOf(payments) + web).single().state)
    }
}
