package com.repodatagraph.adapter.out.render

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.model.CitedEdge
import com.repodatagraph.domain.model.CitedNode
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackStub
import com.repodatagraph.domain.model.ProvenanceSummary
import com.repodatagraph.domain.ontology.OntologyJsonLdContext
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.out.PackRenderer
import org.springframework.stereotype.Component

/**
 * A pack as JSON-LD for a tool that reads linked data (#79, FR6):
 *
 * ```
 * {"@context": {"@vocab": "urn:sdlc:", "sdlc": "urn:sdlc:", "Repository": "sdlc:Repository",
 *               "OWNED_BY": {"@id": "sdlc:OWNED_BY", "@type": "@id"}, ...},
 *  "@graph": [{"@id": "sdlc:Repository:github.com/acme/payments", "@type": "Repository", "cite": "n1",
 *              "anchor": true, "name": "payments", ..., "prov": {"src": "github", "conf": 1.0, ...},
 *              "OWNED_BY": ["sdlc:Team:payments-team"]}, ...],
 *  "sdlc:manifest": {...}}
 * ```
 *
 * The `@context` is the ontology's ([OntologyJsonLdContext]) cut to the types and edges the pack
 * uses, so it resolves every term without fetching anything and costs the budget only what it must.
 * A node shows the properties Markdown would, cut the same way. Each edge is a property of the node
 * it leaves, whose values are the ids it reaches; its citation id and provenance are in the
 * manifest's `citations`, and its confidence in the Markdown and JSON renderings.
 */
@Component
class JsonLdRenderer(
    private val registry: OntologyRegistry,
    private val properties: ContextPackProperties = ContextPackProperties(),
) : PackRenderer {
    override val format: PackFormat = PackFormat.JSONLD

    override fun node(
        node: CitedNode,
        include: PackInclude,
    ): String = JsonRenderer.MAPPER.writeValueAsString(described(node, include)) + ","

    override fun edge(
        edge: CitedEdge,
        include: PackInclude,
    ): String = JsonRenderer.MAPPER.writeValueAsString(mapOf(edge.edge.edge.type to listOf(OntologyJsonLdContext.nodeId(edge.to.id))))

    override fun stub(
        stub: PackStub,
        include: PackInclude,
    ): String =
        JsonRenderer.MAPPER.writeValueAsString(mapOf(stub.edge.edge.type to listOf(OntologyJsonLdContext.nodeId(stub.edge.edge.to.id))))

    override fun render(contents: PackContents): String {
        val include = contents.request.include
        val links = linkedMapOf<String, MutableMap<String, MutableList<String>>>()
        contents.edges.forEach { link(links, it.from.id, it.edge.edge.type, it.to.id) }
        contents.stubs.forEach { link(links, it.edge.edge.from.id, it.edge.edge.type, it.edge.edge.to.id) }
        val graph =
            contents.nodes.map { node ->
                described(node, include).apply {
                    links[node.id].orEmpty().forEach { (type, targets) -> put(type, targets.map(OntologyJsonLdContext::nodeId)) }
                }
            }
        val types = contents.nodes.map { it.node.node.type }
        val edges = contents.edges.map { it.edge.edge.type } + contents.stubs.map { it.edge.edge.type }
        val body =
            linkedMapOf(
                "@context" to OntologyJsonLdContext.context(registry, types, edges),
                "@graph" to graph,
                "${OntologyJsonLdContext.PREFIX}:manifest" to contents.manifest.toMap(),
            )
        return JsonRenderer.MAPPER.writeValueAsString(body)
    }

    /** Only the edges leaving a node the pack holds, which is where Markdown writes them too. */
    private fun link(
        links: MutableMap<String, MutableMap<String, MutableList<String>>>,
        from: String,
        type: String,
        to: String,
    ) {
        links.getOrPut(from) { linkedMapOf() }.getOrPut(type) { mutableListOf() } += to
    }

    private fun described(
        cited: CitedNode,
        include: PackInclude,
    ): MutableMap<String, Any?> {
        val pack = cited.node
        val node = pack.node
        val described =
            linkedMapOf<String, Any?>("@id" to OntologyJsonLdContext.nodeId(node.id), "@type" to node.type, "cite" to cited.cite)
        if (pack.anchor) described["anchor"] = true
        PackText.properties(node, registry, include.properties, properties.summaryProperties).forEach { (name, value) ->
            described[name] = PackText.jsonValue(value)
        }
        if (pack.redacted.isNotEmpty()) described["redacted"] = pack.redacted
        if (include.provenance) described["prov"] = provenance(pack.provenance)
        return described
    }

    private fun provenance(summary: ProvenanceSummary): Map<String, Any?> =
        linkedMapOf<String, Any?>("src" to summary.source, "conf" to summary.confidence, "inferred" to summary.inferred).apply {
            summary.observedAt?.let { put("seen", PackText.day(it)) }
            summary.retiredAt?.let { put("retired", PackText.day(it)) }
        }
}
