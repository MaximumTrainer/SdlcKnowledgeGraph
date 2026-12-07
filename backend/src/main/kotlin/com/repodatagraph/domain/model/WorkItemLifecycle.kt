package com.repodatagraph.domain.model

import java.security.MessageDigest
import java.time.Instant

/**
 * What a derived event (#89, ADR-0024) is about: the deployment that caused it and where it went, and
 * for a work item's event the work item and the change that carried it in or out.
 *
 * @param eventId [DerivedEventId] of the event's kind, work item, change and deployment; the feed
 *   logs one event per id
 * @param status how the deployment ended, as the Deployment says it: SUCCESS or FAILED
 * @param workItems for `deployment.failed`, the work items the deployment would have made live
 * @param lineage `known`, or `unknown` when the deployment's artifact says nothing of its changes
 * @param sourceId the deployment's own identifier in the system that reported it, such as a run URL
 * @param causedBy the sequence of the last write of the deployment derivation had read from the log
 *   when it derived the event; the graph it read may already hold a later one
 */
data class DerivedFacts(
    val eventId: String,
    val deploymentId: String,
    val environmentKey: String,
    val environmentTier: String,
    val status: String,
    val deployedAt: Instant?,
    val workItemUri: String? = null,
    val changeSha: String? = null,
    val workItems: List<String> = emptyList(),
    val lineage: String,
    val sourceId: String? = null,
    val causedBy: Long? = null,
)

/**
 * A derived event before it is logged: its kind, what it is about, and the attribution the feed shows
 * for it, which is the provenance of the deployment that caused it (#89, FR4).
 */
data class DerivedEvent(
    val op: ChangeOp,
    val targetType: String,
    val targetKey: String,
    val facts: DerivedFacts,
    val subjectId: String,
    val subjectKind: String,
    val sourceSystem: String?,
    val syncRunId: String?,
)

/** A derived event's id (#89, FR2): the hex sha256 of its kind, work item URI, change sha and deployment id. */
object DerivedEventId {
    private const val SEPARATOR = '\u001F'

    /**
     * Each fact is ended by the ASCII unit separator, so facts that only run together differently never
     * hash alike; a fact an event does not have is empty.
     */
    fun of(
        kind: String,
        workItemUri: String?,
        changeSha: String?,
        deploymentId: String,
    ): String {
        val text = listOf(kind, workItemUri.orEmpty(), changeSha.orEmpty(), deploymentId).joinToString("") { "$it$SEPARATOR" }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/** A change a deployment's artifact contains, by its id and sha, with the URIs of the work items it implements. */
data class ChangeCarried(
    val id: String,
    val sha: String,
    val workItems: Set<String>,
)

/**
 * A deployment as derivation reads it (#89): how it ended and when, the environment it went to and
 * that environment's tier, the artifact family it is one of - the deployments compared with each
 * other are those of one family to one environment - and the changes its artifact contains.
 *
 * @param family the deployed artifact's registry and name, `ghcr.io/acme/payments`; null when the graph
 *   holds no artifact for it
 * @param lineage [LineageStatus.UNKNOWN] when the artifact contains no change at all
 * @param provenance the Deployment's own, which every event derived from it carries
 */
data class DeploymentSnapshot(
    val id: String,
    val status: String,
    val deployedAt: Instant,
    val environmentKey: String,
    val environmentTier: EnvironmentTier,
    val family: String?,
    val lineage: LineageStatus,
    val changes: List<ChangeCarried>,
    val provenance: Provenance? = null,
) {
    val succeeded: Boolean get() = status == SUCCESS

    val failed: Boolean get() = status == FAILED

    /** The node key of the deployment, from its id. */
    val key: NodeKey get() = NodeKey.parse(id)

    /** The changes it carries that implement [workItem]. */
    fun carrying(workItem: String): List<ChangeCarried> = changes.filter { workItem in it.workItems }

    companion object {
        const val SUCCESS = "SUCCESS"
        const val FAILED = "FAILED"
    }
}

/** A work item's state in one environment (#89, FR5), as the events that reached it would leave it. */
enum class WorkItemState(
    val wire: String,
) {
    /** The latest successful deployment there carries a change implementing it. */
    LIVE("live"),

    /** It was live there, and a later successful deployment stopped carrying it. */
    REGRESSED("regressed"),

    /** No successful deployment there has carried it. */
    NEVER_DEPLOYED("never_deployed"),

    /** The latest successful deployment there says nothing of the changes it contains. */
    UNKNOWN("unknown"),
}

/**
 * A work item's state in one environment, with the deployment that decided it - the latest successful
 * one of a family that carries the work item - and the shas of the changes carrying it there.
 */
data class EnvironmentStatus(
    val environmentKey: String,
    val tier: EnvironmentTier,
    val state: WorkItemState,
    val deploymentId: String?,
    val deployedAt: Instant?,
    val changeShas: List<String>,
)

/** `GET /api/v1/work-items/status` (#89, FR5): where a work item stands in every environment it could be in. */
data class WorkItemStatus(
    val workItem: GraphNode,
    val environments: List<EnvironmentStatus>,
)
