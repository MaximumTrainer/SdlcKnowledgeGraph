package com.repodatagraph.adapter.`in`.rest.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.repodatagraph.domain.model.ContextPack
import com.repodatagraph.domain.model.PackEdge
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.ProvenanceSummary
import io.swagger.v3.oas.annotations.media.Schema
import java.util.SortedMap

/**
 * `POST /api/v1/context-pack` (#96, #79): a template and its start, or anchors; a budget; and how to
 * write the pack. Each field is read as given and refused naming it when missing or out of bounds.
 */
data class ContextPackRequest(
    @field:Schema(description = "#96: the node to start from, as Type:key", example = "Repository:github.com/acme/payments")
    val startId: String? = null,
    @field:Schema(
        description = "#96: the traversal template to walk, one of those GET /api/v1/ontology lists under templates",
        example = "change-impact",
    )
    val template: String? = null,
    @field:Schema(
        description = "#79: 1 to 10 nodes to pack around, each a node id or any identifier GET /api/v1/resolve reads; not with startId",
        example = "[\"Repository:github.com/acme/payments\"]",
    )
    val anchors: List<String>? = null,
    @field:Schema(description = "#79: hops from each anchor, 1 to 3", minimum = "1", maximum = "3", defaultValue = "2")
    val depth: Int? = null,
    @field:Schema(description = "#79: which way to walk: both, out or in", defaultValue = "both")
    val direction: String? = null,
    @field:Schema(description = "#79: the edge types to walk; all when none are named")
    val edgeTypes: List<String>? = null,
    @field:Schema(description = "#79: the node types to reach; all but the registry's own when none are named")
    val nodeTypes: List<String>? = null,
    @field:Schema(
        description = "Leave out a node whose best path is less sure than this: 0.5 for anchors, 0 for a template",
        minimum = "0",
        maximum = "1",
    )
    val minConfidence: Double? = null,
    @field:Schema(
        description =
            "The most nodes the pack may hold beside its start or anchors (1 to 500, #96), or an object " +
                "{maxTokens, maxBytes, maxNodes} naming at least one (#79); tokens and bytes are of the rendered body",
        oneOf = [Int::class, ContextPackBudget::class],
        types = ["integer", "object", "null"],
    )
    val budget: Any? = null,
    @field:Schema(description = "#79: markdown, jsonld or json", defaultValue = "json")
    val format: String? = null,
    @field:Schema(description = "#79: what each node carries", implementation = ContextPackIncludeSchema::class)
    val include: Map<String, Any?>? = null,
    @field:Schema(
        description = "Read the graph as it was at this instant (ISO-8601), rather than now",
        example = "2026-09-10T00:00:00Z",
    )
    val asOf: String? = null,
    @field:Schema(description = "#79: also take in the nodes a change to each anchor reaches (#21); not with asOf")
    val includeImpact: Boolean? = null,
) {
    fun fields() =
        PackRequest.Fields(
            startId = startId,
            template = template,
            anchors = anchors,
            depth = depth,
            direction = direction,
            edgeTypes = edgeTypes,
            nodeTypes = nodeTypes,
            minConfidence = minConfidence,
            budget = budget,
            format = format,
            include = include,
            asOf = asOf,
            includeImpact = includeImpact,
        )
}

/** A budget of tokens, bytes or nodes (#79), for the schema only. */
@Schema(name = "ContextPackBudget")
data class ContextPackBudget(
    @field:Schema(description = "Estimated tokens of the rendered body, at most contextpack.max-tokens")
    val maxTokens: Int? = null,
    @field:Schema(description = "UTF-8 bytes of the rendered body, at most contextpack.max-bytes")
    val maxBytes: Int? = null,
    @field:Schema(description = "Nodes beside the anchors, 1 to 500")
    val maxNodes: Int? = null,
)

/** What a rendered pack carries beside each node's key (#79), for the schema only. */
@Schema(name = "ContextPackInclude")
data class ContextPackIncludeSchema(
    @field:Schema(description = "Each fact's provenance in one line", defaultValue = "true")
    val provenance: Boolean? = null,
    @field:Schema(description = "identity, summary or all", defaultValue = "summary")
    val properties: String? = null,
    @field:Schema(description = "Facts that have ended, marked so; only without asOf", defaultValue = "false")
    val retired: Boolean? = null,
    @field:Schema(description = "An edge to each node the budget left out, naming it", defaultValue = "false")
    val stubs: Boolean? = null,
)

/** A fact's provenance in one line (#96, FR-4); `stale` is judged now, against its source's freshness window. */
data class ProvenanceSummaryResponse(
    val source: String,
    val observedAt: String?,
    val confidence: Double,
    val inferred: Boolean,
    val stale: Boolean,
) {
    companion object {
        fun from(summary: ProvenanceSummary) =
            ProvenanceSummaryResponse(
                source = summary.source,
                observedAt = summary.observedAt?.toString(),
                confidence = summary.confidence,
                inferred = summary.inferred,
                stale = summary.stale,
            )
    }
}

/** A node of a pack, its properties in key order so the same pack is always the same bytes. */
data class ContextPackNodeResponse(
    val id: String,
    val type: String,
    val key: String,
    val label: String,
    val distance: Int,
    val confidence: Double,
    val inferred: Boolean,
    val score: Double,
    val tier: String,
    val props: SortedMap<String, Any?>,
    val via: List<PathStepResponse>,
    val provenance: ProvenanceSummaryResponse,
) {
    companion object {
        fun from(node: PackNode) =
            ContextPackNodeResponse(
                id = node.node.id,
                type = node.node.type,
                key = node.node.key.key,
                label = node.label,
                distance = node.distance,
                confidence = node.confidence,
                inferred = node.inferred,
                score = node.score,
                tier = node.tier.wire,
                props = node.node.props.toSortedMap(),
                via = node.via.map(PathStepResponse::from),
                provenance = ProvenanceSummaryResponse.from(node.provenance),
            )
    }
}

/** An edge of a pack, with the evidence it rests on where it has any: absent, not null, where it has none. */
data class ContextPackEdgeResponse(
    val id: String,
    val type: String,
    val inverse: String,
    val from: String,
    val to: String,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val manifest: String?,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val rule: String?,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val commitSha: String?,
    val props: SortedMap<String, Any?>,
    val provenance: ProvenanceSummaryResponse,
) {
    companion object {
        fun from(edge: PackEdge) =
            ContextPackEdgeResponse(
                id = edge.id,
                type = edge.edge.type,
                inverse = edge.inverse,
                from = edge.edge.from.id,
                to = edge.edge.to.id,
                manifest = edge.manifest,
                rule = edge.rule,
                commitSha = edge.commitSha,
                props = edge.edge.props.toSortedMap(),
                provenance = ProvenanceSummaryResponse.from(edge.provenance),
            )
    }
}

/**
 * The bounded subgraph a task needs (#96): the start, then at most `budget` nodes nearest and most
 * confident first, the edges between them, and how many of the `reached` nodes the budget `cut`.
 */
data class ContextPackResponse(
    val template: String,
    val budget: Int,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val asOf: String?,
    val scoring: ScoringResponse,
    val start: ContextPackNodeResponse,
    val reached: Int,
    val truncated: Boolean,
    val cut: Int,
    val nodes: List<ContextPackNodeResponse>,
    val edges: List<ContextPackEdgeResponse>,
) {
    companion object {
        fun from(pack: ContextPack) =
            ContextPackResponse(
                template = pack.template,
                budget = pack.budget,
                asOf = pack.asOf?.toString(),
                scoring = ScoringResponse.CURRENT,
                start = ContextPackNodeResponse.from(pack.start),
                reached = pack.reached,
                truncated = pack.truncated,
                cut = pack.cut,
                nodes = pack.nodes.map(ContextPackNodeResponse::from),
                edges = pack.edges.map(ContextPackEdgeResponse::from),
            )
    }
}
