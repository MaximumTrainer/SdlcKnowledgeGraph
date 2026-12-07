package com.repodatagraph.application.contextpack

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.model.BudgetUsed
import com.repodatagraph.domain.model.CandidatePath
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.OverBudget
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackCitation
import com.repodatagraph.domain.model.PackContents
import com.repodatagraph.domain.model.PackEdge
import com.repodatagraph.domain.model.PackExclusions
import com.repodatagraph.domain.model.PackManifest
import com.repodatagraph.domain.model.PackNode
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.ProvenanceSummary
import com.repodatagraph.domain.model.RenderedPack
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.out.PackRenderer
import com.repodatagraph.domain.port.out.TokenEstimator
import java.security.MessageDigest
import java.time.Instant

/**
 * What a pack's selection gathered (#79): its [anchors] (a template's start is its one anchor), the
 * nearest path to every other node the caller may see, the edges among them, and what the walk says
 * of itself.
 */
internal data class Gathered(
    val template: String?,
    val anchors: List<GraphNode>,
    val paths: List<CandidatePath>,
    val edges: Collection<GraphEdge>,
    val truncated: Boolean,
)

/** How a node of a pack is described, as #96 describes it, and how a fact's provenance is put in a line. */
internal class PackDescriber(
    val node: (CandidatePath, List<GraphNode>) -> PackNode,
    val placements: (List<GraphNode>) -> Map<String, List<GraphNode>>,
    val summary: (Provenance) -> ProvenanceSummary,
)

/**
 * Turns what a selection gathered into a written pack (#79, FR3, FR4, FR9; docs/adr/0022): each node
 * redacted as the policy says and scored, those less sure than asked set aside, the rest ranked (a
 * template's by #96's order, anchors' by [Relevance]) and packed to the budget by [Packer], and the
 * manifest made of what was kept and what was not.
 */
internal class PackAssembly(
    private val request: PackRequest,
    private val registry: OntologyRegistry,
    private val properties: ContextPackProperties,
    private val renderer: PackRenderer,
    private val estimator: TokenEstimator,
    private val describer: PackDescriber,
    private val policyRevision: String?,
    private val now: Instant,
) {
    private val relevance = Relevance(properties)
    private val at = request.asOf ?: now

    fun assemble(
        gathered: Gathered,
        visibility: PackVisibility,
    ): RenderedPack {
        val anchors =
            gathered.anchors.map { anchor ->
                described(CandidatePath(anchor, emptyList()), emptyList(), visibility).copy(relevance = Relevance.ANCHOR, anchor = true)
            }
        val placed = describer.placements(gathered.paths.map { it.target })
        val nodes = gathered.paths.map { path -> scored(described(path, placed[path.target.id].orEmpty(), visibility)) }
        val (kept, below) = nodes.partition { it.confidence >= request.minConfidence }
        val ranked = anchors + if (gathered.template != null) ContextPackRanking.rank(kept) else kept.sortedWith(Relevance.ORDER)
        val ids = (anchors + nodes).mapTo(hashSetOf()) { it.node.id }
        val edges =
            gathered.edges
                .filter { it.from.id in ids && it.to.id in ids }
                .map { PackEdge(it, registry.inverseOf(it.type).orEmpty(), retired(describer.summary(it.provenance), it.provenance)) }
                .distinctBy { it.id }
                .sortedBy { it.id }
        val exclusions = Exclusions(nodes.size, below.size, visibility.hidden.size, gathered.truncated)
        val packer =
            Packer(renderer, estimator, request.budget, request.include) { packed, used ->
                contents(gathered, packed, used, exclusions)
            }
        val result = packer.pack(ranked, edges, below)
        return RenderedPack(result.body, request.format, result.contents.manifest)
    }

    private data class Exclusions(
        val candidates: Int,
        val belowConfidence: Int,
        val byPolicy: Int,
        val truncated: Boolean,
    )

    private fun described(
        path: CandidatePath,
        placedIn: List<GraphNode>,
        visibility: PackVisibility,
    ): PackNode {
        val described = describer.node(path, placedIn)
        val original = path.target
        return described.copy(
            node = visibility.redacted(original),
            redacted = visibility.redactions(original),
            provenance = retired(described.provenance, original.provenance),
        )
    }

    private fun scored(node: PackNode): PackNode =
        node.copy(relevance = relevance.score(node.node.type, node.distance, node.confidence, node.provenance.observedAt, at))

    /** When a fact ended, said only of a pack read as the graph is now: one read as of an instant shows only what held then. */
    private fun retired(
        summary: ProvenanceSummary,
        provenance: Provenance,
    ): ProvenanceSummary = if (request.asOf == null && provenance.validTo != null) summary.copy(retiredAt = provenance.validTo) else summary

    private fun contents(
        gathered: Gathered,
        packed: Packer.Packed,
        used: BudgetUsed,
        exclusions: Exclusions,
    ): PackContents {
        val citations = linkedMapOf<String, PackCitation>()
        packed.nodes.forEach { citations[it.cite] = PackCitation(it.id) }
        (packed.edges.map { it.cite to it.edge } + packed.stubs.map { it.cite to it.edge })
            .sortedBy { (cite, _) -> cite.drop(1).toInt() }
            .forEach { (cite, edge) -> citations[cite] = PackCitation.of(edge) }
        val manifest =
            PackManifest(
                candidates = exclusions.candidates,
                includedNodes = packed.nodes.size,
                includedEdges = packed.edges.size,
                includedStubs = packed.stubs.size,
                excluded =
                    PackExclusions(
                        belowConfidence = exclusions.belowConfidence,
                        byPolicy = exclusions.byPolicy,
                        overBudget = packed.overBudget.take(PackManifest.OVER_BUDGET_LISTED).map { OverBudget(it.node.id, it.relevance) },
                        overBudgetCount = packed.overBudget.size,
                        truncatedCandidates = exclusions.truncated,
                    ),
                requested = request.budget,
                used = used,
                estimator = estimator.name,
                asOf = request.asOf,
                policyRevision = policyRevision,
                citations = citations,
            )
        return PackContents(
            request = request,
            template = gathered.template,
            reached = exclusions.candidates,
            truncated = gathered.truncated || packed.overBudget.isNotEmpty(),
            cut = packed.overBudget.size,
            nodes = packed.nodes,
            edges = packed.edges,
            stubs = packed.stubs,
            manifest = manifest,
        )
    }

    companion object {
        /** A budget of tokens or bytes above what this instance allows is refused naming the field, before anything is read. */
        fun requireWithinCaps(
            budget: PackBudget,
            properties: ContextPackProperties,
        ) {
            budget.maxTokens?.takeIf { it > properties.maxTokens }?.let {
                throw InvalidQueryParameterException("budget.maxTokens", "maxTokens must be at most ${properties.maxTokens}, was $it")
            }
            budget.maxBytes?.takeIf { it > properties.maxBytes }?.let {
                throw InvalidQueryParameterException("budget.maxBytes", "maxBytes must be at most ${properties.maxBytes}, was $it")
            }
        }

        /** The SHA-256 of a body as it is sent, in hex. */
        fun hash(body: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(body.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
