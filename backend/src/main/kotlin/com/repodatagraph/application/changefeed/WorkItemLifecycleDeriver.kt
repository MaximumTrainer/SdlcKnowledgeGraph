package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.ChangeCarried
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.DeploymentSnapshot
import com.repodatagraph.domain.model.DerivedEvent
import com.repodatagraph.domain.model.DerivedEventId
import com.repodatagraph.domain.model.DerivedFacts
import com.repodatagraph.domain.model.EnvironmentStatus
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.LineageStatus
import com.repodatagraph.domain.model.WorkItemState

/**
 * What a deployment means for the work items it carries (#89, ADR-0024), worked out once by the graph
 * rather than by every consumer.
 *
 * A deployment is compared with the one before it: the latest earlier successful deployment of the
 * same artifact family to the same environment whose lineage is known. Comparing within a family is
 * what stops a deployment of another service to the same environment reading as a rollback of this
 * one. Then:
 *
 * - a successful deployment makes live each work item a change it carries implements, where the
 *   deployment before did not carry that change, and regresses each one a change the deployment
 *   before carried implements, where it no longer does - a rollback or a revert;
 * - a failed one names, in one `deployment.failed`, the work items it would have made live;
 * - one whose artifact says nothing of its changes says so in `deployment.lineage_unknown`, and
 *   nothing about work items, so silence can be told from "nothing changed";
 * - one that has not ended, or ended otherwise, says nothing yet.
 *
 * A work item's [status] in each environment is the same comparison made along the whole history.
 * Pure: the same deployments give the same events, in the same order, with the same ids.
 */
class WorkItemLifecycleDeriver {
    fun derive(
        deployment: DeploymentSnapshot,
        previous: DeploymentSnapshot?,
        causedBy: Long,
    ): List<DerivedEvent> {
        if (!deployment.succeeded && !deployment.failed) return emptyList()
        val unknown = deployment.lineage == LineageStatus.UNKNOWN
        val before = if (unknown) emptyList() else previous?.changes.orEmpty()
        val arriving = newIn(deployment.changes, before)
        val events = mutableListOf<DerivedEvent>()
        if (deployment.failed) {
            val carried = arriving.flatMap { it.workItems }.distinct().sorted()
            events += deploymentEvent(ChangeOp.DEPLOYMENT_FAILED, deployment, causedBy, carried)
        }
        if (unknown) {
            events += deploymentEvent(ChangeOp.DEPLOYMENT_LINEAGE_UNKNOWN, deployment, causedBy)
        } else if (deployment.succeeded) {
            events += workItemEvents(ChangeOp.WORK_ITEM_LIVE, arriving, deployment, causedBy)
            events += workItemEvents(ChangeOp.WORK_ITEM_REGRESSED, newIn(before, deployment.changes), deployment, causedBy)
        }
        return events
    }

    /**
     * [workItem]'s state in each environment [history] reaches: [history] is every deployment of each
     * family that has carried it. Most critical environment first, then by name.
     *
     * Per family, the latest successful deployment decides: unknown when its lineage is, live when it
     * carries the work item, regressed when an earlier one did, and otherwise never deployed. Where
     * families disagree, regressed wins over live - a work item one of whose services was rolled back
     * is not wholly live - and live over unknown, and unknown over never deployed.
     */
    fun status(
        workItem: String,
        history: List<DeploymentSnapshot>,
    ): List<EnvironmentStatus> =
        history
            .groupBy { it.environmentKey }
            .map { (environment, deployments) ->
                val tier = deployments.minOf { it.environmentTier }
                deployments
                    .groupBy { it.family }
                    .values
                    .map { family -> familyStatus(workItem, environment, tier, family) }
                    .minBy { PRECEDENCE.indexOf(it.state) }
            }.sortedWith(compareBy<EnvironmentStatus> { it.tier.ordinal }.thenBy { it.environmentKey })

    private fun familyStatus(
        workItem: String,
        environment: String,
        tier: EnvironmentTier,
        deployments: List<DeploymentSnapshot>,
    ): EnvironmentStatus {
        val succeeded = deployments.filter { it.succeeded }.sortedWith(IN_ORDER)
        val latest =
            succeeded.lastOrNull()
                ?: return EnvironmentStatus(environment, tier, WorkItemState.NEVER_DEPLOYED, null, null, emptyList())
        val carrying = latest.carrying(workItem)
        val state =
            when {
                latest.lineage == LineageStatus.UNKNOWN -> WorkItemState.UNKNOWN
                carrying.isNotEmpty() -> WorkItemState.LIVE
                succeeded.dropLast(1).any { it.carrying(workItem).isNotEmpty() } -> WorkItemState.REGRESSED
                else -> WorkItemState.NEVER_DEPLOYED
            }
        val decided = state != WorkItemState.NEVER_DEPLOYED
        return EnvironmentStatus(
            environmentKey = environment,
            tier = tier,
            state = state,
            deploymentId = latest.id.takeIf { decided },
            deployedAt = latest.deployedAt.takeIf { decided },
            changeShas = carrying.map { it.sha }.distinct().sorted(),
        )
    }

    /** The changes of [changes] that [before] does not hold, by id. */
    private fun newIn(
        changes: List<ChangeCarried>,
        before: List<ChangeCarried>,
    ): List<ChangeCarried> {
        val held = before.map { it.id }.toSet()
        return changes.filter { it.id !in held }.distinctBy { it.id }
    }

    /** One event per work item and change, ordered by work item, then change. */
    private fun workItemEvents(
        op: ChangeOp,
        changes: List<ChangeCarried>,
        deployment: DeploymentSnapshot,
        causedBy: Long,
    ): List<DerivedEvent> =
        changes
            .flatMap { change -> change.workItems.map { it to change } }
            .distinctBy { (workItem, change) -> workItem to change.sha }
            .sortedWith(compareBy<Pair<String, ChangeCarried>> { it.first }.thenBy { it.second.sha })
            .map { (workItem, change) ->
                event(op, WORK_ITEM, workItem, facts(op, deployment, causedBy, workItem, change.sha), deployment)
            }

    private fun deploymentEvent(
        op: ChangeOp,
        deployment: DeploymentSnapshot,
        causedBy: Long,
        workItems: List<String> = emptyList(),
    ): DerivedEvent = event(op, DEPLOYMENT, deployment.key.key, facts(op, deployment, causedBy, workItems = workItems), deployment)

    private fun facts(
        op: ChangeOp,
        deployment: DeploymentSnapshot,
        causedBy: Long,
        workItem: String? = null,
        changeSha: String? = null,
        workItems: List<String> = emptyList(),
    ) = DerivedFacts(
        eventId = DerivedEventId.of(op.wireName, workItem, changeSha, deployment.id),
        deploymentId = deployment.id,
        environmentKey = deployment.environmentKey,
        environmentTier = deployment.environmentTier.wire,
        status = deployment.status,
        deployedAt = deployment.deployedAt,
        workItemUri = workItem,
        changeSha = changeSha,
        workItems = workItems,
        lineage = deployment.lineage.wire,
        sourceId = deployment.provenance?.sourceId,
        causedBy = causedBy,
    )

    /**
     * The event as the feed attributes it (#89, FR4): to whoever wrote the deployment, or the system
     * for a deployment a scheduled run wrote, from the deployment's source system and run.
     */
    private fun event(
        op: ChangeOp,
        targetType: String,
        targetKey: String,
        facts: DerivedFacts,
        deployment: DeploymentSnapshot,
    ): DerivedEvent {
        val provenance = deployment.provenance
        val writer = provenance?.writtenBy
        return DerivedEvent(
            op = op,
            targetType = targetType,
            targetKey = targetKey,
            facts = facts,
            subjectId = writer ?: SYSTEM,
            subjectKind = if (writer == null) SYSTEM else provenance.principalType ?: USER,
            sourceSystem = provenance?.sourceSystem,
            syncRunId = provenance?.syncRunId,
        )
    }

    private companion object {
        const val WORK_ITEM = "ExternalWorkItem"
        const val DEPLOYMENT = "Deployment"
        const val SYSTEM = "system"
        const val USER = "user"

        /** Deployment time, then id, so two at the same instant still have an order. */
        val IN_ORDER = compareBy<DeploymentSnapshot> { it.deployedAt }.thenBy { it.id }

        val PRECEDENCE = listOf(WorkItemState.REGRESSED, WorkItemState.LIVE, WorkItemState.UNKNOWN, WorkItemState.NEVER_DEPLOYED)
    }
}
