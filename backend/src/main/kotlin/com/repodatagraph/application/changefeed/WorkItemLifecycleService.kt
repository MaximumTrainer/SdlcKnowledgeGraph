package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.DerivedEvent
import com.repodatagraph.domain.model.LineageTraversal
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.DeploymentLifecycleReads
import com.repodatagraph.domain.port.out.DerivedEventLog
import com.repodatagraph.observability.LogEvents

/**
 * Derives the lifecycle events (#89, FR1, ADR-0024) from the change log, read as an ordered outbox.
 *
 * A deployment is made by several writes - the Deployment, the artifact's DEPLOYED_TO, the
 * TO_ENVIRONMENT - each its own transaction, logged in that transaction. So derivation does not run
 * inside any one of them, which would see the deployment half made; it reads the log after the
 * position it last reached, and derives each deployment one of those writes touched, once a batch,
 * in the order the log has them. The log holds only what committed, so an event is never derived
 * for a deployment whose write did not.
 *
 * A batch's events and the new position are appended in one transaction, and only if the position
 * is still where the batch began, so a round that fails derives the batch again and two rounds can
 * never both append it. Each event's id ([com.repodatagraph.domain.model.DerivedEventId]) is unique
 * in the log, so deriving a deployment again - replayed, restated, or read twice - logs nothing new.
 *
 * Nothing is published to a listener: this runs on the feed's scheduler, apart from every write,
 * and the stream and webhooks pick its events up from the log as they do any other.
 */
class WorkItemLifecycleService(
    private val log: ChangeLog,
    private val derived: DerivedEventLog,
    private val reads: DeploymentLifecycleReads,
    private val lineage: () -> LineageTraversal,
    private val deriver: WorkItemLifecycleDeriver = WorkItemLifecycleDeriver(),
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val onDerived: (List<DerivedEvent>) -> Unit = {},
) {
    /**
     * Derives one batch, of at most [batchSize] events of the log.
     *
     * @return how many events of the log it read; 0 when derivation is at the head, or another round
     *   moved the position first
     */
    fun deriveNext(): Int {
        val from = derived.derivedThrough()
        val head = log.head()
        val start = maxOf(from, head.oldestSequence - 1)
        if (start > from) LogEvents.changefeedDerivationSkipped((start - from).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val batch = log.after(start, batchSize)
        if (batch.isEmpty()) return 0
        val events = derive(batch)
        val appended = derived.append(from, batch.last().sequence, events)
        if (appended != null && appended > 0) onDerived(events)
        return if (appended == null) 0 else batch.size
    }

    /** The events of each deployment [batch] touched, in the order of the last write that touched it. */
    private fun derive(batch: List<ChangeEvent>): List<DerivedEvent> {
        val traversal = lineage()
        val triggers = triggers(batch, traversal)
        val snapshots = if (triggers.isEmpty()) emptyMap() else reads.snapshots(triggers.keys, traversal)
        return triggers.flatMap { (deployment, causedBy) ->
            snapshots[deployment]?.let { snapshot -> deriver.derive(snapshot, reads.previous(snapshot, traversal), causedBy) }.orEmpty()
        }
    }

    /**
     * The deployments [batch] touched in a way that can change what they carry where, each with the
     * sequence of the last write that touched it: the Deployment created, restored, or its status or
     * time changed; an artifact's deployment edge or a placement edge stated. In the order of those
     * last writes.
     */
    private fun triggers(
        batch: List<ChangeEvent>,
        traversal: LineageTraversal,
    ): Map<NodeKey, Long> {
        val touched = linkedMapOf<NodeKey, Long>()
        batch.forEach { event ->
            deploymentOf(event, traversal)?.let { deployment ->
                touched.remove(deployment)
                touched[deployment] = event.sequence
            }
        }
        return touched
    }

    private fun deploymentOf(
        event: ChangeEvent,
        traversal: LineageTraversal,
    ): NodeKey? {
        val edge = event.edge
        return when {
            edge != null && event.op in EDGE_STATED && edge.type in traversal.deployedAs -> deployment(edge.toId)
            edge != null && event.op in EDGE_STATED && edge.type in traversal.placement -> deployment(edge.fromId)
            edge == null && event.targetType == DEPLOYMENT && deploymentChanged(event) -> NodeKey(DEPLOYMENT, event.targetKey)
            else -> null
        }
    }

    private fun deploymentChanged(event: ChangeEvent): Boolean =
        event.op in NODE_STATED || (event.op == ChangeOp.NODE_UPDATED && event.changedProperties.any { it in DERIVED_FROM })

    private fun deployment(id: String): NodeKey? = NodeKey.parse(id).takeIf { it.type == DEPLOYMENT }

    companion object {
        const val DEFAULT_BATCH_SIZE = 500
        private const val DEPLOYMENT = "Deployment"
        private val NODE_STATED = setOf(ChangeOp.NODE_CREATED, ChangeOp.NODE_RESTORED)
        private val EDGE_STATED = setOf(ChangeOp.EDGE_CREATED, ChangeOp.EDGE_UPDATED)

        /** The Deployment's properties a derivation reads: how it ended, and when, which orders it. */
        private val DERIVED_FROM = setOf("status", "deployedAt")
    }
}
