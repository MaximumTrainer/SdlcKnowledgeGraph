package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.ChangeCursor
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.policy.FilterItem
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.FilterResult
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.PolicyDecisionPoint

/**
 * A page of the change feed (#76, FR2, FR3, FR7), read in batches from the log until it is full, the
 * log ends or [maxScan] events have been read.
 *
 * Each event passes the reader's filters, then the policy as the reader - a node's change is shown
 * only when its type is one the reader may see, an edge's only when both its ends' types are, and a
 * property the reader may not see is not named as changed - then the neighbourhood, when one is asked
 * for. The cursor moves past every event read, kept or not, so a withheld event is never read twice,
 * and the page says how many the policy withheld.
 */
class ChangeFeedService(
    private val log: ChangeLog,
    private val policy: PolicyDecisionPoint,
    private val neighbourhoods: NeighbourhoodResolver,
    private val maxScan: Int = ChangeFeedSettings.DEFAULT_MAX_SCAN,
) : ChangeFeedUseCase {
    override fun head(): ChangeLogHead = log.head()

    override fun page(
        subject: Subject,
        query: ChangeQuery,
    ): ChangePage {
        val head = log.head()
        val start = ChangeCursor.startAfter(query, head, log::firstAtOrAfter)
        val around = around(query)
        val kept = mutableListOf<ChangeEvent>()
        var cursor = start
        var scanned = 0
        var withheld = 0
        while (kept.size < query.limit && scanned < maxScan) {
            val batch = log.after(cursor, minOf(maxOf(query.limit, MIN_BATCH), maxScan - scanned))
            if (batch.isEmpty()) break
            val candidates = batch.mapNotNull { event -> around(event)?.takeIf { query.filters.matches(event) } }
            val visibility = visibility(subject, candidates)
            val byId = candidates.associateBy { it.sequence }
            for (event in batch) {
                cursor = event.sequence
                scanned++
                val candidate = byId[event.sequence]
                when {
                    candidate == null -> Unit
                    visible(candidate, visibility) -> kept += redacted(candidate, visibility)
                    else -> withheld++
                }
                if (kept.size >= query.limit) break
            }
        }
        return ChangePage(kept, cursor, head.latestSequence, head.oldestSequence, withheld)
    }

    override fun resume(query: ChangeQuery): Long {
        if (query.cursor == null && query.since == null) return log.head().latestSequence
        return ChangeCursor.startAfter(query, log.head(), log::firstAtOrAfter)
    }

    /**
     * The neighbourhood filter for one page, read once: an event on the node, on a node around it or
     * on an edge touching either is kept as it is, and any other is dropped - unless the walk was cut
     * short, when it is let through marked, since it may be in the part that was not read.
     */
    private fun around(query: ChangeQuery): (ChangeEvent) -> ChangeEvent? {
        val root = query.filters.nodeId ?: return { it }
        val neighbourhood = neighbourhoods.around(root, query.filters.neighbourhoodDepth ?: 1)
        val near = neighbourhood.ids + root
        return { event ->
            val ids = listOf(event.targetId) + listOfNotNull(event.edge?.fromId, event.edge?.toId)
            when {
                ids.any { it in near } -> event
                neighbourhood.truncated -> event.copy(filterTruncated = true)
                else -> null
            }
        }
    }

    private fun visibility(
        subject: Subject,
        events: List<ChangeEvent>,
    ): FilterResult {
        if (events.isEmpty()) return FilterResult.EMPTY
        val items =
            events
                .flatMap { event ->
                    val edge = event.edge
                    if (edge == null) {
                        listOf(FilterItem(event.targetId, event.targetType))
                    } else {
                        listOf(FilterItem(edge.fromId, edge.endTypes[0]), FilterItem(edge.toId, edge.endTypes[1]))
                    }
                }.distinctBy { it.id }
        return policy.filter(FilterRequest(subject, items))
    }

    private fun visible(
        event: ChangeEvent,
        visibility: FilterResult,
    ): Boolean {
        val edge = event.edge ?: return visibility.visible(event.targetId)
        return visibility.visible(edge.fromId) && visibility.visible(edge.toId)
    }

    private fun redacted(
        event: ChangeEvent,
        visibility: FilterResult,
    ): ChangeEvent {
        if (event.edge != null) return event
        val hidden = visibility.redactions(event.targetId)
        return if (hidden.isEmpty()) event else event.copy(changedProperties = event.changedProperties - hidden.toSet())
    }

    private companion object {
        const val MIN_BATCH = 100
    }
}
