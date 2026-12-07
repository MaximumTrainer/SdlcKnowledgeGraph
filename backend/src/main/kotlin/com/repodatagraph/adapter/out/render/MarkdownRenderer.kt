package com.repodatagraph.adapter.out.render

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.model.CitedEdge
import com.repodatagraph.domain.model.CitedNode
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackEdge
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PackStub
import com.repodatagraph.domain.model.ProvenanceSummary
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.out.PackRenderer
import org.springframework.stereotype.Component

/**
 * A pack as compact Markdown for a prompt (#79, FR5), in exactly this shape, so prompts built on it
 * and the golden files that hold it stay stable:
 *
 * ```
 * # Context pack (1 anchor, depth 2, asOf current, 1 842/2 000 tokens)
 * ## [n1] Repository github.com/acme/payments  (anchor)
 * - host: github.com · org: acme · name: payments · defaultBranch: main
 * - prov: github conf=1.00 seen=2026-09-10
 * - [e1] OWNED_BY → [n2] Team payments-team  (conf=1.00, src=github)
 * - [e2] DEPENDS_ON{kind=library, manifest=build.gradle.kts} → [n3] Repository github.com/acme/shared-lib  (conf=0.95, inferred, src=github)
 * ## [n2] Team payments-team
 * ...
 * ## Not included
 * - 1 node below confidence 0.5 · 1 removed by policy · 3 over budget (best: Repository github.com/acme/web 0.61)
 * ```
 *
 * Each node is a heading with its citation id, type and key, then its properties, its provenance and
 * the properties the policy redacted; each edge is written once, under the node it leaves. Nothing in
 * the body depends on the moment it is written.
 */
@Component
class MarkdownRenderer(
    private val registry: OntologyRegistry,
    private val properties: ContextPackProperties = ContextPackProperties(),
) : PackRenderer {
    override val format: PackFormat = PackFormat.MARKDOWN

    override fun node(
        node: CitedNode,
        include: PackInclude,
    ): String =
        buildString {
            val pack = node.node
            val marks = listOfNotNull("anchor".takeIf { pack.anchor }, pack.provenance.retiredAt?.let { "retired ${PackText.day(it)}" })
            append("## [").append(node.cite).append("] ").append(name(pack))
            if (marks.isNotEmpty()) append("  (").append(marks.joinToString(", ")).append(')')
            append('\n')
            val shown = PackText.properties(pack.node, registry, include.properties, properties.summaryProperties)
            if (shown.isNotEmpty()) {
                append("- ").append(shown.joinToString(" · ") { (name, value) -> "$name: ${PackText.text(value)}" }).append('\n')
            }
            if (include.provenance) append("- prov: ").append(provenance(pack.provenance)).append('\n')
            if (pack.redacted.isNotEmpty()) append("- redacted: ").append(pack.redacted.joinToString(", ")).append('\n')
        }

    override fun edge(
        edge: CitedEdge,
        include: PackInclude,
    ): String =
        buildString {
            append("- [")
                .append(edge.cite)
                .append("] ")
                .append(edge.edge.edge.type)
                .append(edgeProperties(edge.edge))
            append(" → [").append(edge.to.cite).append("] ").append(name(edge.to.node))
            if (include.provenance) append("  (").append(edgeProvenance(edge.edge.provenance)).append(')')
            append('\n')
        }

    override fun stub(
        stub: PackStub,
        include: PackInclude,
    ): String =
        buildString {
            val name = if (stub.outgoing) stub.edge.edge.type else stub.edge.inverse.ifEmpty { stub.edge.edge.type }
            append("- [")
                .append(stub.cite)
                .append("] ")
                .append(name)
                .append(edgeProperties(stub.edge))
            append(" → ")
                .append(name(stub.far))
                .append(" [not included, score ")
                .append(PackText.decimal(stub.far.relevance))
                .append(']')
            append('\n')
        }

    override fun render(contents: PackContents): String =
        buildString {
            append(header(contents))
            val edgesFrom = contents.edges.groupBy { it.from.cite }
            val stubsAt = contents.stubs.groupBy { it.near.cite }
            val include = contents.request.include
            contents.nodes.forEach { node ->
                append(node(node, include))
                edgesFrom[node.cite].orEmpty().forEach { append(edge(it, include)) }
                stubsAt[node.cite].orEmpty().forEach { append(stub(it, include)) }
            }
            append(footer(contents))
        }

    private fun header(contents: PackContents): String {
        val request = contents.request
        val selection = request.selection
        val anchors =
            when (selection) {
                is PackSelection.Anchors -> selection.anchors.size
                is PackSelection.Template -> 1
            }
        val shape =
            when (selection) {
                is PackSelection.Anchors -> "depth ${selection.depth}"
                is PackSelection.Template -> "template ${selection.template}"
            }
        val used = contents.manifest.used
        val budget = request.budget
        val spent =
            when {
                budget.maxTokens != null -> "${PackText.count(used.tokens)}/${PackText.count(budget.maxTokens)} tokens"
                budget.maxBytes != null -> "${PackText.count(used.bytes)}/${PackText.count(budget.maxBytes)} bytes"
                else -> "${used.nodes}/${budget.maxNodes} nodes"
            }
        val asOf = request.asOf?.toString() ?: "current"
        return "# Context pack ($anchors ${if (anchors == 1) "anchor" else "anchors"}, $shape, asOf $asOf, $spent)\n"
    }

    private fun footer(contents: PackContents): String {
        val excluded = contents.manifest.excluded
        val parts =
            listOfNotNull(
                excluded.belowConfidence.takeIf { it > 0 }?.let {
                    "${if (it == 1) "1 node" else "$it nodes"} below confidence ${PackText.plain(contents.request.minConfidence)}"
                },
                excluded.byPolicy.takeIf { it > 0 }?.let { "$it removed by policy" },
                excluded.overBudgetCount.takeIf { it > 0 }?.let { count ->
                    val best = excluded.overBudget.firstOrNull()
                    val named = best?.let { " (best: ${it.nodeId.replaceFirst(':', ' ')} ${PackText.decimal(it.score)})" }
                    "$count over budget" + named.orEmpty()
                },
                "candidates cut at the walk's limit".takeIf { excluded.truncatedCandidates },
            )
        return if (parts.isEmpty()) "" else "## Not included\n- ${parts.joinToString(" · ")}\n"
    }

    private fun name(node: PackNode): String = "${node.node.type} ${node.node.key.key}"

    private fun provenance(summary: ProvenanceSummary): String =
        buildString {
            append(summary.source).append(" conf=").append(PackText.decimal(summary.confidence))
            if (summary.inferred) append(" inferred")
            summary.observedAt?.let { append(" seen=").append(PackText.day(it)) }
        }

    private fun edgeProvenance(summary: ProvenanceSummary): String =
        listOfNotNull(
            "conf=${PackText.decimal(summary.confidence)}",
            "inferred".takeIf { summary.inferred },
            "src=${summary.source}",
            summary.retiredAt?.let { "retired ${PackText.day(it)}" },
        ).joinToString(", ")

    private fun edgeProperties(edge: PackEdge): String {
        val shown = PackText.edgeProperties(edge.edge, registry)
        return if (shown.isEmpty()) "" else shown.joinToString(", ", "{", "}") { (name, value) -> "$name=${PackText.text(value)}" }
    }
}
