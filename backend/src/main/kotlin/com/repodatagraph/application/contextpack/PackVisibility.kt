package com.repodatagraph.application.contextpack

import com.repodatagraph.domain.exception.PolicyDeniedException
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.policy.FilterItem
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.FilterResult
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.observability.LogEvents

/**
 * What of a pack's candidates the caller may see (#79, FR9; ADR-0020): the policy's filter, asked for
 * the subject of the request, before anything is ranked. A node it hides is never a candidate, so it
 * costs no budget and is never a stub, and is counted in [hidden]; a property it redacts is taken out
 * before anything is rendered. Every node is asked about once, however many times a walk reaches it.
 */
class PackVisibility(
    private val policy: PolicyDecisionPoint,
    subjects: CurrentSubject,
) {
    private val subject = subjects.current()
    private val seen = hashMapOf<String, List<String>?>()

    /** The ids of the nodes hidden so far. */
    val hidden: Set<String> get() = seen.filterValues { it == null }.keys

    /** Of [nodes], those the caller may see; the rest are remembered as hidden. */
    fun visible(nodes: Collection<GraphNode>): List<GraphNode> {
        val asked = nodes.filter { it.id !in seen }.distinctBy { it.id }
        if (asked.isNotEmpty()) {
            val result: FilterResult = policy.filter(FilterRequest(subject, asked.map { FilterItem(it.id, it.type) }))
            asked.forEach { seen[it.id] = if (result.visible(it.id)) result.redactions(it.id) else null }
            val redacted =
                result.allowed.values
                    .flatten()
                    .distinct()
                    .sorted()
            if (result.denied.isNotEmpty() || redacted.isNotEmpty()) LogEvents.policyRedacted(subject.id, result.denied.size, redacted)
        }
        return nodes.filter { seen[it.id] != null }
    }

    /** The anchors, every one of which the caller must be able to see: a pack never starts from what it may not read. */
    fun requireVisible(anchors: Collection<GraphNode>) {
        val refused = anchors.firstOrNull { it !in visible(listOf(it)) } ?: return
        throw PolicyDeniedException(SENSITIVITY, "${refused.type} is above what the subject is cleared for")
    }

    /** The properties the policy takes out of [node], in name order. */
    fun redactions(node: GraphNode): List<String> = seen[node.id].orEmpty().filter { it in node.props }.sorted()

    /** [node] without the properties the policy takes out of it. */
    fun redacted(node: GraphNode): GraphNode {
        val removed = redactions(node)
        return if (removed.isEmpty()) node else node.copy(props = node.props - removed.toSet())
    }

    private companion object {
        const val SENSITIVITY = "sensitivity"
    }
}
