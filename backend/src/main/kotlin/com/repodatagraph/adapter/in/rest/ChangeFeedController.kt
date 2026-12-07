package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.application.changefeed.ChangeEventWire
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * `GET /api/v1/changes` (#76, FR2, FR3): a page of the graph's change log, after a cursor, filtered by
 * the reader's filters and then by the policy as the reader. A parameter out of bounds is a 400 naming
 * it; a cursor older than the log a 410 saying where the log now begins ([ChangeFeedExceptionHandler]).
 */
@RestController
@Tag(name = "Change feed", description = "The graph's changes, in order, as a page, a stream or webhooks")
class ChangeFeedController(
    private val feed: ChangeFeedUseCase,
    private val subjects: CurrentSubject,
) {
    @GetMapping("/api/v1/changes")
    @Operation(
        summary = "A page of the graph's changes after a cursor",
        description =
            "Each change after `cursor` (exclusive), in sequence order: what changed and how, the names of the properties " +
                "that changed - never their values - and who changed it. Without a cursor, from the first change at or after " +
                "`since`; without either, the last `limit` changes. The reader's filters apply first, then the policy as the " +
                "reader: a change to something the reader may not see is left out and counted in `truncatedByPolicy`. " +
                "`nextCursor` is where to ask from next. A cursor older than the log is 410 with `oldestSequence`: resync " +
                "from a full read, then follow from the head.",
    )
    @Suppress("LongParameterList") // One per filter the feed takes.
    fun changes(
        @Parameter(description = "The sequence to read after; events with a greater sequence are returned")
        @RequestParam(required = false) cursor: Long?,
        @Parameter(description = "Without a cursor, start at the first change at or after this instant (ISO-8601)")
        @RequestParam(required = false) since: String?,
        @Parameter(description = "How many changes, 1 to 1000 (default 100)")
        @RequestParam(required = false) limit: Int?,
        @Parameter(description = "Comma-separated node types: changes to nodes of these types, and to edges touching one")
        @RequestParam(required = false) types: String?,
        @Parameter(description = "Comma-separated edge types: changes to edges of these types")
        @RequestParam(required = false) edgeTypes: String?,
        @Parameter(description = "Changes to a node, or an edge end, whose key starts with this")
        @RequestParam(required = false) keyPrefix: String?,
        @Parameter(description = "Changes on this node (Type:key) and its neighbourhood")
        @RequestParam(required = false) nodeId: String?,
        @Parameter(description = "How many hops of nodeId's neighbourhood, 1 or 2 (default 1)")
        @RequestParam(required = false) depth: Int?,
        @Parameter(description = "Comma-separated event kinds, such as work_item.live, or families of them, such as work_item.*")
        @RequestParam(required = false) ops: String?,
        @Parameter(description = "Comma-separated environment tiers: derived lifecycle events (#89) of deployments to these")
        @RequestParam(required = false) environmentTiers: String?,
    ): ChangePageResponse {
        val bounded = limit ?: ChangeQuery.DEFAULT_LIMIT
        if (bounded !in
            1..ChangeQuery.MAX_LIMIT
        ) {
            throw InvalidQueryParameterException("limit", "limit must be 1 to ${ChangeQuery.MAX_LIMIT}")
        }
        val query =
            ChangeQuery(
                cursor = ChangeParameters.cursor(cursor, "cursor"),
                since = ChangeParameters.since(since),
                limit = bounded,
                filters = ChangeParameters.filters(types, edgeTypes, keyPrefix, nodeId, depth, ops, environmentTiers),
            )
        return ChangePageResponse.of(feed.page(subjects.current(), query))
    }
}

/** The query parameters a page and a stream of the feed share, read and checked the same way. */
internal object ChangeParameters {
    fun cursor(
        value: Long?,
        field: String,
    ): Long? {
        if (value != null && value < 0) throw InvalidQueryParameterException(field, "$field must be a sequence, 0 or more")
        return value
    }

    fun since(value: String?): Instant? =
        value?.takeIf { it.isNotBlank() }?.let {
            try {
                Instant.parse(it)
            } catch (_: DateTimeParseException) {
                throw InvalidQueryParameterException("since", "since must be an ISO-8601 instant, was '$it'")
            }
        }

    @Suppress("LongParameterList") // One per filter the feed takes.
    fun filters(
        types: String?,
        edgeTypes: String?,
        keyPrefix: String?,
        nodeId: String?,
        depth: Int?,
        ops: String? = null,
        environmentTiers: String? = null,
    ): ChangeFilters {
        val node = nodeId?.takeIf { it.isNotBlank() }
        val kinds = names(ops)
        val tiers = names(environmentTiers)
        val problem =
            when {
                kinds.any { !ChangeFilters.isKnownOp(it) } ->
                    "ops" to "unknown event kind '${kinds.first { !ChangeFilters.isKnownOp(it) }}'"
                tiers.any { !ChangeFilters.isKnownTier(it) } ->
                    "environmentTiers" to "unknown environment tier '${tiers.first { !ChangeFilters.isKnownTier(it) }}'"
                depth != null && node == null -> "nodeId" to "depth needs a nodeId"
                depth != null && depth !in 1..MAX_DEPTH -> "depth" to "depth must be 1 or 2"
                node != null && !isNodeId(node) -> "nodeId" to "nodeId must be a node id, Type:key"
                else -> null
            }
        if (problem != null) throw InvalidQueryParameterException(problem.first, problem.second)
        return ChangeFilters(
            types = names(types),
            edgeTypes = names(edgeTypes),
            keyPrefix = keyPrefix?.takeIf { it.isNotEmpty() },
            nodeId = node,
            depth = depth,
            ops = kinds,
            environmentTiers = tiers,
        )
    }

    private fun isNodeId(value: String): Boolean = value.indexOf(':') in 1 until value.length - 1

    private fun names(value: String?): Set<String> =
        value
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toCollection(linkedSetOf())
            .orEmpty()

    private const val MAX_DEPTH = 2
}

/** A page of the change feed, as `GET /api/v1/changes` answers it. */
@Schema(name = "ChangePage")
data class ChangePageResponse(
    val items: List<ChangeEventWire>,
    @field:Schema(description = "The sequence to ask from next: the last event read, whether or not it was kept")
    val nextCursor: Long,
    @field:Schema(description = "The newest sequence in the log")
    val latestSequence: Long,
    @field:Schema(description = "The oldest sequence the log still keeps; a cursor before it is expired")
    val oldestSequence: Long,
    @field:Schema(description = "How many events this page read and the policy withheld from the reader")
    val truncatedByPolicy: Int,
) {
    companion object {
        fun of(page: ChangePage) =
            ChangePageResponse(
                page.items.map(ChangeEventWire::of),
                page.nextCursor,
                page.latestSequence,
                page.oldestSequence,
                page.truncatedByPolicy,
            )
    }
}
