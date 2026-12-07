package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.exception.NodeNotFoundException
import com.repodatagraph.domain.model.LineageTraversal
import com.repodatagraph.domain.model.WorkItemStatus
import com.repodatagraph.domain.ontology.IdentityResolver
import com.repodatagraph.domain.port.`in`.WorkItemStatusUseCase
import com.repodatagraph.domain.port.out.DeploymentLifecycleReads
import com.repodatagraph.domain.port.out.GraphStore

/**
 * A work item's state in each environment (#89, FR5), computed from the graph by the derivation that
 * publishes its events ([WorkItemLifecycleDeriver.status]), so a consumer that missed some events
 * reconciles to what they would have told it. Read from the graph rather than from the log, which the
 * archive trims. A work item is found by its URI exactly as written (ADR-0012).
 */
class WorkItemStatusService(
    private val graphStore: GraphStore,
    private val identityResolver: IdentityResolver,
    private val reads: DeploymentLifecycleReads,
    private val lineage: () -> LineageTraversal,
    private val deriver: WorkItemLifecycleDeriver = WorkItemLifecycleDeriver(),
) : WorkItemStatusUseCase {
    override fun statusOf(uri: String?): WorkItemStatus {
        if (uri.isNullOrBlank()) throw InvalidQueryParameterException(URI, "uri is required")
        val key = identityResolver.keyFor(WORK_ITEM, mapOf(URI to uri))
        val workItem = graphStore.findNode(key) ?: throw NodeNotFoundException(listOf(key))
        val history = reads.historyOf(workItem.key, lineage())
        return WorkItemStatus(workItem, deriver.status(workItem.key.key, history))
    }

    private companion object {
        const val WORK_ITEM = "ExternalWorkItem"
        const val URI = "uri"
    }
}
