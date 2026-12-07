package com.repodatagraph.adapter.out.render

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.repodatagraph.domain.model.CitedEdge
import com.repodatagraph.domain.model.CitedNode
import com.repodatagraph.domain.model.ImpactScoring
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackEdge
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PackStub
import com.repodatagraph.domain.model.ProvenanceSummary
import com.repodatagraph.domain.port.out.PackRenderer
import org.springframework.stereotype.Component

/**
 * A pack as JSON for a program (#79, FR1): the subgraph, every node and edge with its citation id,
 * and the manifest inline. It is the answer #96 gave, field for field, with `cite`, `relevance`,
 * `anchor` and `redacted` added to each node, `cite` to each edge, the stubs, and the manifest;
 * so a caller of #96 reads what it read before. A pack from a template has its `start` apart from
 * its `nodes`, as #96 had it; a pack around anchors lists them in `anchors` and holds them in
 * `nodes`.
 *
 * Every map is written in a fixed order and properties by name, so the same pack is the same bytes.
 */
@Component
class JsonRenderer : PackRenderer {
    override val format: PackFormat = PackFormat.JSON

    override fun node(
        node: CitedNode,
        include: PackInclude,
    ): String = MAPPER.writeValueAsString(node(node)) + ","

    override fun edge(
        edge: CitedEdge,
        include: PackInclude,
    ): String = MAPPER.writeValueAsString(edge(edge.cite, edge.edge)) + ","

    override fun stub(
        stub: PackStub,
        include: PackInclude,
    ): String = MAPPER.writeValueAsString(stub(stub)) + ","

    override fun render(contents: PackContents): String {
        val request = contents.request
        val selection = request.selection
        val body = linkedMapOf<String, Any?>()
        if (selection is PackSelection.Template) body["template"] = selection.template
        if (selection is PackSelection.Anchors) {
            body["anchors"] = contents.anchors.map { it.id }
            body["depth"] = selection.depth
        }
        val budget = request.budget
        body["budget"] = if (budget.nodesOnly) budget.maxNodes else (contents.manifest.toMap()["budget"] as Map<*, *>)["requested"]
        request.asOf?.let { body["asOf"] = it.toString() }
        body["scoring"] = SCORING
        val start = contents.nodes.firstOrNull { it.node.anchor }.takeIf { selection is PackSelection.Template }
        start?.let { body["start"] = node(it) }
        body["reached"] = contents.reached
        body["truncated"] = contents.truncated
        body["cut"] = contents.cut
        body["nodes"] = contents.nodes.filter { it !== start }.map(::node)
        body["edges"] = contents.edges.map { edge(it.cite, it.edge) }
        if (request.include.stubs) body["stubs"] = contents.stubs.map(::stub)
        body["manifest"] = contents.manifest.toMap()
        return MAPPER.writeValueAsString(body)
    }

    private fun node(cited: CitedNode): Map<String, Any?> {
        val pack: PackNode = cited.node
        val node = pack.node
        return linkedMapOf<String, Any?>(
            "cite" to cited.cite,
            "id" to node.id,
            "type" to node.type,
            "key" to node.key.key,
            "label" to pack.label,
            "anchor" to pack.anchor,
            "distance" to pack.distance,
            "confidence" to pack.confidence,
            "inferred" to pack.inferred,
            "relevance" to pack.relevance,
            "score" to pack.score,
            "tier" to pack.tier.wire,
            "props" to node.props.toSortedMap(),
            "via" to
                pack.via.map {
                    linkedMapOf(
                        "edge" to it.edge,
                        "from" to it.from,
                        "to" to it.to,
                        "confidence" to it.confidence,
                        "inferred" to it.inferred,
                    )
                },
            "provenance" to provenance(pack.provenance),
        ).apply { if (pack.redacted.isNotEmpty()) put("redacted", pack.redacted) }
    }

    private fun edge(
        cite: String,
        edge: PackEdge,
    ): Map<String, Any?> =
        linkedMapOf<String, Any?>("cite" to cite, "id" to edge.id, "type" to edge.edge.type, "inverse" to edge.inverse)
            .apply {
                put("from", edge.edge.from.id)
                put("to", edge.edge.to.id)
                edge.manifest?.let { put("manifest", it) }
                edge.rule?.let { put("rule", it) }
                edge.commitSha?.let { put("commitSha", it) }
                put("props", edge.edge.props.toSortedMap())
                put("provenance", provenance(edge.provenance))
            }

    private fun stub(stub: PackStub): Map<String, Any?> =
        linkedMapOf(
            "cite" to stub.cite,
            "id" to stub.edge.id,
            "type" to stub.edge.edge.type,
            "from" to stub.edge.edge.from.id,
            "to" to stub.edge.edge.to.id,
            "notIncluded" to stub.far.node.id,
            "relevance" to stub.far.relevance,
        )

    private fun provenance(summary: ProvenanceSummary): Map<String, Any?> =
        linkedMapOf<String, Any?>(
            "source" to summary.source,
            "observedAt" to summary.observedAt?.toString(),
            "confidence" to summary.confidence,
            "inferred" to summary.inferred,
            "stale" to summary.stale,
        ).apply { summary.retiredAt?.let { put("retiredAt", it.toString()) } }

    companion object {
        /** Its own mapper, not the application's: what a pack's bytes are must not depend on how the API is configured. */
        val MAPPER: ObjectMapper =
            ObjectMapper()
                .registerModule(JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

        val SCORING: Map<String, Any?> =
            linkedMapOf(
                "version" to ImpactScoring.VERSION,
                "formula" to ImpactScoring.FORMULA,
                "tierWeights" to ImpactScoring.TIER_WEIGHTS.mapKeys { it.key.wire }.toSortedMap(),
                "pathMatchBoost" to ImpactScoring.PATH_MATCH_BOOST,
            )
    }
}
