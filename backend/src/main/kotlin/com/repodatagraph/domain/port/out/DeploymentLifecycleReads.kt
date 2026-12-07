package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.DeploymentSnapshot
import com.repodatagraph.domain.model.LineageTraversal
import com.repodatagraph.domain.model.NodeKey

/**
 * The reads derivation makes of the graph (#89): deployments as [DeploymentSnapshot]s, along the edges
 * the registry's [LineageTraversal] names. A deployment counts while it is current, and once a newer
 * one of its family retired it as superseded, since it is then history derivation compares against;
 * a deployment retired for any other reason does not count. Closed changes and work items do not.
 */
interface DeploymentLifecycleReads {
    /**
     * The snapshots of [deployments] that are complete: of an artifact, and placed in an environment.
     * A deployment not yet both is left out, and is derived once the write that completes it is logged.
     */
    fun snapshots(
        deployments: Collection<NodeKey>,
        lineage: LineageTraversal,
    ): Map<NodeKey, DeploymentSnapshot>

    /**
     * The latest successful deployment before [deployment] of the same family to the same environment
     * whose lineage is known; null when there is none.
     */
    fun previous(
        deployment: DeploymentSnapshot,
        lineage: LineageTraversal,
    ): DeploymentSnapshot?

    /** Every deployment, of any status, of each artifact family that has contained a change implementing [workItem]. */
    fun historyOf(
        workItem: NodeKey,
        lineage: LineageTraversal,
    ): List<DeploymentSnapshot>
}
