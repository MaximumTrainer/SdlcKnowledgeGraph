package com.repodatagraph.domain.model

import com.repodatagraph.domain.exception.CursorExpiredException
import java.time.Instant

/**
 * What a change did (#76, FR1), under the name the feed publishes it by. Proposals (#74) are named
 * here so a client can rely on the vocabulary, though nothing on this branch writes them yet.
 *
 * The last four are derived (#89, ADR-0024): not a write to the graph but what a deployment's writes
 * mean for the work items it carries, published once by the graph rather than worked out by every
 * consumer. Each carries [DerivedFacts].
 */
enum class ChangeOp(
    val wireName: String,
) {
    NODE_CREATED("node.created"),
    NODE_UPDATED("node.updated"),
    NODE_RETIRED("node.retired"),
    NODE_RESTORED("node.restored"),
    NODE_DELETED("node.deleted"),
    EDGE_CREATED("edge.created"),
    EDGE_UPDATED("edge.updated"),
    EDGE_DELETED("edge.deleted"),
    PROPOSAL_ACCEPTED("proposal.accepted"),
    PROPOSAL_REJECTED("proposal.rejected"),
    WORK_ITEM_LIVE("work_item.live"),
    WORK_ITEM_REGRESSED("work_item.regressed"),
    DEPLOYMENT_FAILED("deployment.failed"),
    DEPLOYMENT_LINEAGE_UNKNOWN("deployment.lineage_unknown"),
    ;

    /** The family it belongs to, the part before the dot: `node`, `work_item`, `deployment`. */
    val family: String get() = wireName.substringBefore('.')

    companion object {
        fun fromWireName(value: String): ChangeOp? = entries.firstOrNull { it.wireName == value }
    }
}

/** The relationship a change was to: its type and its two ends, as `Type:key` ids. */
data class ChangedEdge(
    val type: String,
    val fromId: String,
    val toId: String,
) {
    /** The ends' types, read from their ids. */
    val endTypes: List<String> get() = listOf(fromId, toId).map { it.substringBefore(':') }

    /** The ends' keys, read from their ids. */
    val endKeys: List<String> get() = listOf(fromId, toId).map { it.substringAfter(':') }
}

/**
 * One change to the graph (#76, FR1): what changed and how, the names of the properties that changed
 * - never their values - and who changed it. An edge's change is about the node it starts from, so
 * [targetType] and [targetKey] are its from end and [edge] names both.
 *
 * @param sequence its place in the log: gap-free and ever-increasing, the cursor a client resumes from
 * @param filterTruncated set on an event a neighbourhood filter let through because the neighbourhood
 *   was cut short by its limit, so its reader knows it may not be about the neighbourhood at all
 * @param derived what a derived event (#89) is about; null for a change to the graph itself
 */
data class ChangeEvent(
    val sequence: Long,
    val occurredAt: Instant,
    val op: ChangeOp,
    val targetType: String,
    val targetKey: String,
    val changedProperties: List<String> = emptyList(),
    val edge: ChangedEdge? = null,
    val subjectId: String,
    val subjectKind: String,
    val sourceSystem: String? = null,
    val syncRunId: String? = null,
    val filterTruncated: Boolean = false,
    val derived: DerivedFacts? = null,
) {
    /** The id of the node the change is about. */
    val targetId: String get() = "$targetType:$targetKey"

    /** Every node type the change touches: its target's, and an edge's other end's. */
    val types: Set<String> get() = setOf(targetType) + edge?.endTypes.orEmpty()
}

/**
 * Which events a reader wants (#76, FR2, FR7).
 *
 * - [types] keeps a node of a listed type, and an edge with either end of one;
 * - [edgeTypes] keeps an edge of a listed type, and on its own keeps no nodes;
 * - [keyPrefix] keeps an event whose target's key, or either end's, starts with it;
 * - [nodeId] and [depth] keep the events on a node and its neighbourhood, up to two hops out. The
 *   neighbourhood is read from the graph, so [matches] leaves it to the feed;
 * - [ops] keeps events of those kinds, `family.*` a whole family such as `work_item.*` (#89);
 * - [environmentTiers] keeps derived events in an environment of those tiers, and no other event,
 *   since a change to the graph itself is in no environment (#89).
 */
data class ChangeFilters(
    val types: Set<String> = emptySet(),
    val edgeTypes: Set<String> = emptySet(),
    val keyPrefix: String? = null,
    val nodeId: String? = null,
    val depth: Int? = null,
    val ops: Set<String> = emptySet(),
    val environmentTiers: Set<String> = emptySet(),
) {
    fun matches(event: ChangeEvent): Boolean = kind(event) && prefix(event) && op(event) && tier(event)

    private fun op(event: ChangeEvent): Boolean = ops.isEmpty() || event.op.wireName in ops || "${event.op.family}$FAMILY_SUFFIX" in ops

    private fun tier(event: ChangeEvent): Boolean = environmentTiers.isEmpty() || event.derived?.environmentTier in environmentTiers

    private fun kind(event: ChangeEvent): Boolean {
        val edge = event.edge
        return when {
            edge != null -> (edgeTypes.isEmpty() || edge.type in edgeTypes) && (types.isEmpty() || edge.endTypes.any { it in types })
            types.isNotEmpty() -> event.targetType in types
            else -> edgeTypes.isEmpty()
        }
    }

    private fun prefix(event: ChangeEvent): Boolean {
        val prefix = keyPrefix ?: return true
        val keys = listOf(event.targetKey) + event.edge?.endKeys.orEmpty()
        return keys.any { it.startsWith(prefix) }
    }

    /** The neighbourhood's depth, one hop unless it says otherwise; null without a node. */
    val neighbourhoodDepth: Int? get() = nodeId?.let { depth ?: 1 }

    companion object {
        private const val FAMILY_SUFFIX = ".*"

        /** Every value [ops] may hold: each kind of event, and each family of them as `family.*`. */
        val KNOWN_OPS: List<String> =
            ChangeOp.entries.map { it.wireName } + ChangeOp.entries.map { it.family + FAMILY_SUFFIX }.distinct()

        /** Whether [op] names a kind of event the feed publishes, or a family of them. */
        fun isKnownOp(op: String): Boolean = op in KNOWN_OPS

        /** Whether [tier] is an environment tier (#87), as the derived events name it. */
        fun isKnownTier(tier: String): Boolean = EnvironmentTier.entries.any { it.wire == tier }
    }
}

/**
 * A request for a page of the feed (#76, FR2): after [cursor] (exclusive), else from the first event
 * at or after [since], else the last [limit] events.
 */
data class ChangeQuery(
    val cursor: Long? = null,
    val since: Instant? = null,
    val limit: Int = DEFAULT_LIMIT,
    val filters: ChangeFilters = ChangeFilters(),
) {
    companion object {
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 1000
    }
}

/**
 * A page of the feed: the events the reader may see, the cursor to ask from next - the last event
 * read, kept or not - where the log stands, and how many events the policy withheld.
 */
data class ChangePage(
    val items: List<ChangeEvent>,
    val nextCursor: Long,
    val latestSequence: Long,
    val oldestSequence: Long,
    val truncatedByPolicy: Int,
)

/** Where the log stands: its newest sequence (0 when empty) and its oldest still kept. */
data class ChangeLogHead(
    val latestSequence: Long,
    val oldestSequence: Long,
)

/** Where a page of the feed starts (#76, FR2). */
object ChangeCursor {
    /**
     * The sequence a page reads after. A cursor older than the event before the oldest kept is
     * refused rather than moved forward, since its reader would otherwise miss what was trimmed.
     *
     * @throws CursorExpiredException when the cursor is older than the log
     */
    fun startAfter(
        query: ChangeQuery,
        head: ChangeLogHead,
        firstAtOrAfter: (Instant) -> Long?,
    ): Long {
        val earliest = head.oldestSequence - 1
        val cursor = query.cursor
        val since = query.since
        return when {
            cursor != null -> {
                if (cursor < earliest) throw CursorExpiredException(cursor, head.oldestSequence)
                cursor
            }
            since != null -> firstAtOrAfter(since)?.let { it - 1 } ?: head.latestSequence
            else -> maxOf(earliest, head.latestSequence - query.limit, 0)
        }
    }
}
