package com.repodatagraph.application.changefeed

import com.fasterxml.jackson.annotation.JsonInclude
import com.repodatagraph.domain.model.ChangeEvent
import io.swagger.v3.oas.annotations.media.Schema

/**
 * A change event as every reader of the feed receives it (#76): a page, the stream and a webhook
 * batch all carry exactly this, so a client parses one shape whichever way it follows the graph.
 * `occurredAt` is an ISO-8601 instant; a field with nothing to say is left out.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "ChangeEvent", description = "One change to the graph: what changed and how, never the values")
data class ChangeEventWire(
    @field:Schema(description = "Its place in the log: gap-free, ever-increasing, the cursor to resume from", example = "42")
    val sequence: Long,
    @field:Schema(description = "When the change was committed", example = "2026-12-01T10:00:00Z")
    val occurredAt: String,
    @field:Schema(
        description = "What the change did",
        allowableValues = [
            "node.created", "node.updated", "node.retired", "node.restored", "node.deleted",
            "edge.created", "edge.updated", "edge.deleted", "proposal.accepted", "proposal.rejected",
        ],
    )
    val op: String,
    @field:Schema(description = "The type of the node changed, or of an edge's from end", example = "Repository")
    val targetType: String,
    @field:Schema(description = "The key of the node changed, or of an edge's from end", example = "github.com/acme/payments")
    val targetKey: String,
    @field:Schema(description = "The relationship changed, for an edge's change")
    val edge: Edge?,
    @field:Schema(description = "The names of the properties that changed; never their values")
    val changedProperties: List<String>,
    @field:Schema(description = "Who made the change", example = "dan")
    val subjectId: String,
    @field:Schema(description = "What kind of subject made it", allowableValues = ["user", "service", "agent", "system"])
    val subjectKind: String,
    @field:Schema(description = "The source system the write stated", example = "github")
    val sourceSystem: String?,
    @field:Schema(description = "The sync run that made the change, where one did")
    val syncRunId: String?,
    @field:Schema(description = "True when a neighbourhood filter let this through because its walk was cut short")
    val filterTruncated: Boolean?,
) {
    /** An edge's type and its ends, as `Type:key` ids. */
    data class Edge(
        val type: String,
        val fromId: String,
        val toId: String,
    )

    companion object {
        fun of(event: ChangeEvent): ChangeEventWire =
            ChangeEventWire(
                sequence = event.sequence,
                occurredAt = event.occurredAt.toString(),
                op = event.op.wireName,
                targetType = event.targetType,
                targetKey = event.targetKey,
                edge = event.edge?.let { Edge(it.type, it.fromId, it.toId) },
                changedProperties = event.changedProperties,
                subjectId = event.subjectId,
                subjectKind = event.subjectKind,
                sourceSystem = event.sourceSystem,
                syncRunId = event.syncRunId,
                filterTruncated = event.filterTruncated.takeIf { it },
            )
    }
}
