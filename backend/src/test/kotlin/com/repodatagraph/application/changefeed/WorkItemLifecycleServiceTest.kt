package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.ChangeCarried
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.DeploymentSnapshot
import com.repodatagraph.domain.model.DerivedEvent
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.LineageStatus
import com.repodatagraph.domain.model.LineageTraversal
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.DeploymentLifecycleReads
import com.repodatagraph.domain.port.out.DerivedEventLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Derivation as an ordered outbox (#89, FR1): the change log is read from where derivation last got
 * to, each deployment a write completed is derived once per batch in log order, and the events are
 * appended in one transaction with the new position, so an event exists only for a deployment whose
 * write committed, and a batch is either all derived or not at all.
 */
class WorkItemLifecycleServiceTest {
    private val at = Instant.parse("2026-09-13T11:00:00Z")
    private val lineage = LineageTraversal(setOf("DEPLOYED_TO"), setOf("CONTAINS"), setOf("IMPLEMENTS"), setOf("TO_ENVIRONMENT"))
    private val task = "chorus://task/01JABC"
    private val d1 = NodeKey("Deployment", "acme/payments:1.4.0#production#1")
    private val d2 = NodeKey("Deployment", "acme/payments:1.3.0#production#2")

    private fun event(
        sequence: Long,
        op: ChangeOp,
        type: String,
        key: String,
        changed: List<String> = emptyList(),
        edge: ChangedEdge? = null,
    ) = ChangeEvent(sequence, at, op, type, key, changed, edge, subjectId = "dan", subjectKind = "user")

    private fun deployed(
        sequence: Long,
        deployment: NodeKey,
    ) = listOf(
        event(sequence, ChangeOp.NODE_CREATED, deployment.type, deployment.key, listOf("status", "deployedAt")),
        event(
            sequence + 1,
            ChangeOp.EDGE_CREATED,
            "Artifact",
            "acme/payments:1.4.0",
            edge = ChangedEdge("DEPLOYED_TO", "Artifact:acme/payments:1.4.0", deployment.id),
        ),
        event(
            sequence + 2,
            ChangeOp.EDGE_CREATED,
            deployment.type,
            deployment.key,
            edge = ChangedEdge("TO_ENVIRONMENT", deployment.id, "Environment:production"),
        ),
    )

    private fun snapshot(
        key: NodeKey,
        minutes: Long,
        carries: Boolean,
    ) = DeploymentSnapshot(
        id = key.id,
        status = "SUCCESS",
        deployedAt = at.plusSeconds(minutes * 60),
        environmentKey = "production",
        environmentTier = EnvironmentTier.PRODUCTION,
        family = "ghcr.io/acme/payments",
        lineage = LineageStatus.KNOWN,
        changes =
            listOf(
                if (carries) {
                    ChangeCarried(
                        "Change:r@a1b2c3",
                        "a1b2c3",
                        setOf(task),
                    )
                } else {
                    ChangeCarried("Change:r@f00d", "f00d", emptySet())
                },
            ),
    )

    private class ListLog(
        val events: MutableList<ChangeEvent>,
        var oldest: Long = 1,
    ) : ChangeLog {
        override fun head() = ChangeLogHead(events.maxOfOrNull { it.sequence } ?: 0, oldest)

        override fun after(
            sequence: Long,
            limit: Int,
        ) = events.filter { it.sequence > sequence }.sortedBy { it.sequence }.take(limit)

        override fun firstAtOrAfter(instant: Instant): Long? = null

        override fun trim(before: Instant): Long = 0
    }

    private class Appended(
        var through: Long = 0,
        var moved: Boolean = false,
    ) : DerivedEventLog {
        val batches = mutableListOf<Triple<Long, Long, List<DerivedEvent>>>()

        override fun derivedThrough(): Long = through

        override fun append(
            from: Long,
            through: Long,
            events: List<DerivedEvent>,
        ): Int? {
            if (moved || from != this.through) return null
            batches += Triple(from, through, events)
            this.through = through
            return events.size
        }
    }

    private class Reads(
        val snapshots: Map<NodeKey, DeploymentSnapshot>,
        val previous: Map<String, DeploymentSnapshot> = emptyMap(),
    ) : DeploymentLifecycleReads {
        val asked = mutableListOf<NodeKey>()

        override fun snapshots(
            deployments: Collection<NodeKey>,
            lineage: LineageTraversal,
        ): Map<NodeKey, DeploymentSnapshot> {
            asked += deployments
            return snapshots.filterKeys { it in deployments }
        }

        override fun previous(
            deployment: DeploymentSnapshot,
            lineage: LineageTraversal,
        ): DeploymentSnapshot? = previous[deployment.id]

        override fun historyOf(
            workItem: NodeKey,
            lineage: LineageTraversal,
        ): List<DeploymentSnapshot> = error("not asked")
    }

    private fun service(
        log: ChangeLog,
        derived: DerivedEventLog,
        reads: DeploymentLifecycleReads,
        batchSize: Int = 100,
    ) = WorkItemLifecycleService(log, derived, reads, { lineage }, WorkItemLifecycleDeriver(), batchSize)

    @Test
    fun `each deployment a write completed is derived once, in log order, and appended with the new position`() {
        val log = ListLog((deployed(1, d1) + deployed(4, d2)).toMutableList())
        val first = snapshot(d1, 0, carries = true)
        val second = snapshot(d2, 10, carries = false)
        val reads = Reads(mapOf(d1 to first, d2 to second), previous = mapOf(second.id to first))
        val derived = Appended()

        val read = service(log, derived, reads).deriveNext()

        assertEquals(6, read)
        assertEquals(listOf(d1, d2), reads.asked)
        val (from, through, events) = derived.batches.single()
        assertEquals(0L to 6L, from to through)
        assertEquals(listOf(ChangeOp.WORK_ITEM_LIVE, ChangeOp.WORK_ITEM_REGRESSED), events.map { it.op })
        assertEquals(listOf(3L, 6L), events.map { it.facts.causedBy })
    }

    @Test
    fun `at the head there is nothing to derive and nothing is written`() {
        val derived = Appended(through = 3)

        val read = service(ListLog(deployed(1, d1).toMutableList()), derived, Reads(emptyMap())).deriveNext()

        assertEquals(0, read)
        assertEquals(emptyList<Any>(), derived.batches)
    }

    @Test
    fun `a deployment not yet placed or not yet of an artifact derives nothing, but the position moves on`() {
        val derived = Appended()

        service(ListLog(deployed(1, d1).take(2).toMutableList()), derived, Reads(emptyMap())).deriveNext()

        assertEquals(Triple(0L, 2L, emptyList<DerivedEvent>()), derived.batches.single())
    }

    @Test
    fun `only the writes that can change what a deployment carries start a derivation`() {
        val events =
            mutableListOf(
                event(1, ChangeOp.NODE_UPDATED, "Deployment", d1.key, listOf("deployedBy")),
                event(2, ChangeOp.NODE_RETIRED, "Deployment", d1.key),
                event(3, ChangeOp.NODE_CREATED, "Team", "platform"),
                event(4, ChangeOp.WORK_ITEM_LIVE, "ExternalWorkItem", task),
                event(5, ChangeOp.EDGE_DELETED, "Artifact", "a", edge = ChangedEdge("DEPLOYED_TO", "Artifact:a", d1.id)),
                event(6, ChangeOp.NODE_UPDATED, "Deployment", d2.key, listOf("status")),
            )
        val reads = Reads(emptyMap())

        service(ListLog(events), Appended(), reads).deriveNext()

        assertEquals(listOf(d2), reads.asked)
    }

    @Test
    fun `a batch reads at most its size, and the next call carries on from there`() {
        val log = ListLog((deployed(1, d1) + deployed(4, d2)).toMutableList())
        val derived = Appended()
        val service = service(log, derived, Reads(emptyMap()), batchSize = 4)

        assertEquals(4, service.deriveNext())
        assertEquals(2, service.deriveNext())
        assertEquals(0, service.deriveNext())
        assertEquals(listOf(0L to 4L, 4L to 6L), derived.batches.map { it.first to it.second })
    }

    @Test
    fun `when another writer moved the position first, this batch is dropped rather than appended twice`() {
        val derived = Appended(moved = true)

        val read = service(ListLog(deployed(1, d1).toMutableList()), derived, Reads(mapOf(d1 to snapshot(d1, 0, true)))).deriveNext()

        assertEquals(0, read)
        assertEquals(emptyList<Any>(), derived.batches)
    }

    @Test
    fun `a position older than the log starts again at the oldest event kept`() {
        val log = ListLog((deployed(1, d1) + deployed(4, d2)).toMutableList(), oldest = 4)
        val derived = Appended()

        service(log, derived, Reads(emptyMap())).deriveNext()

        assertEquals(0L to 6L, derived.batches.single().let { it.first to it.second })
    }
}
