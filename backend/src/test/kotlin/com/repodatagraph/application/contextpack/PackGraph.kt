package com.repodatagraph.application.contextpack

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.adapter.out.render.JsonLdRenderer
import com.repodatagraph.adapter.out.render.JsonRenderer
import com.repodatagraph.adapter.out.render.MarkdownRenderer
import com.repodatagraph.adapter.out.tokens.HeuristicTokenEstimator
import com.repodatagraph.application.freshness.FactFreshness
import com.repodatagraph.application.impact.TraversalFilterBuilder
import com.repodatagraph.application.neighbourhood.SubgraphMapper
import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.model.AffectedNode
import com.repodatagraph.domain.model.Direction
import com.repodatagraph.domain.model.FreshnessPolicy
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.ImpactResult
import com.repodatagraph.domain.model.ImpactSpec
import com.repodatagraph.domain.model.IncidentEdge
import com.repodatagraph.domain.model.NeighbourStep
import com.repodatagraph.domain.model.Neighbours
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.RenderedPack
import com.repodatagraph.domain.model.SourceLag
import com.repodatagraph.domain.policy.AgentActionDecision
import com.repodatagraph.domain.policy.AgentFact
import com.repodatagraph.domain.policy.AuthzRequest
import com.repodatagraph.domain.policy.Decision
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.FilterResult
import com.repodatagraph.domain.policy.PolicyStatus
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ImpactUseCase
import com.repodatagraph.domain.port.`in`.NodeLookupUseCase
import com.repodatagraph.domain.port.`in`.SourceFreshnessUseCase
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.ImpactQueryPort
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.TokenEstimator
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.core.io.DefaultResourceLoader
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * A small graph in memory, and the context pack service over it, as the application wires it (#79):
 * the store answers each step as the adapter does, the policy hides the types it is told to and
 * redacts the properties it is told to, and the clock stands still. What Cypher finds the edges is
 * the integration suite's business; what the service makes of them is the business of the tests that
 * use this.
 */
class PackGraph(
    val properties: ContextPackProperties = ContextPackProperties(),
    val estimator: TokenEstimator = HeuristicTokenEstimator(),
) {
    val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    val now: Instant = Instant.parse("2026-09-30T12:00:00Z")
    private val seen: Instant = Instant.parse("2026-09-01T09:00:00Z")

    val nodes = linkedMapOf<String, GraphNode>()
    val edges = mutableListOf<GraphEdge>()

    /** The node types the policy hides from the caller. */
    val hiddenTypes = mutableSetOf<String>()

    /** The properties the policy takes out of each node of a type. */
    val redactions = mutableMapOf<String, List<String>>()

    /** What a change to each node reaches, as #21 would answer it. */
    val impacts = mutableMapOf<String, List<AffectedNode>>()

    /** Every filter the policy was asked, in order. */
    val filtered = mutableListOf<List<String>>()

    fun provenance(
        source: String = "github",
        observedAt: Instant? = seen,
        confidence: Double = 1.0,
        validTo: Instant? = null,
    ) = Provenance(
        sourceSystem = source,
        ingestedAt = seen,
        observedAt = observedAt,
        confidence = confidence,
        inferred = confidence < 1.0,
        validFrom = seen,
        validTo = validTo,
    )

    fun node(
        id: String,
        props: Map<String, Any?>,
        provenance: Provenance = provenance(),
    ): GraphNode = GraphNode(NodeKey.parse(id), props, provenance).also { nodes[it.id] = it }

    fun edge(
        type: String,
        from: GraphNode,
        to: GraphNode,
        props: Map<String, Any?> = emptyMap(),
        provenance: Provenance = provenance(),
    ): GraphEdge = GraphEdge(type, from.key, to.key, props, provenance).also { edges += it }

    fun repository(name: String) =
        node("Repository:github.com/acme/$name", mapOf("host" to "github.com", "org" to "acme", "name" to name, "defaultBranch" to "main"))

    fun team(name: String) = node("Team:$name", mapOf("name" to name, "email" to "$name@acme.example"))

    fun service(
        name: String,
        tier: String = "gold",
    ) = node("Service:$name", mapOf("name" to name, "tier" to tier))

    val graphStore: GraphStore =
        mock<GraphStore>().also { store ->
            whenever(store.findNode(any())).thenAnswer { nodes[(it.arguments[0] as NodeKey).id] }
            whenever(store.findNode(any(), any())).thenAnswer { nodes[(it.arguments[0] as NodeKey).id] }
            whenever(store.neighbourhood(any(), any())).thenAnswer {
                @Suppress("UNCHECKED_CAST")
                answer(it.arguments[0] as Collection<NodeKey>, it.arguments[1] as NeighbourStep)
            }
        }

    private val impactQueries: ImpactQueryPort =
        mock<ImpactQueryPort>().also { whenever(it.placements(any(), any())).thenReturn(emptyMap()) }

    private val lookup =
        object : NodeLookupUseCase {
            override fun resolve(identifier: String): GraphNode? =
                nodes.values.firstOrNull { it.key.key == identifier || it.props["name"] == identifier }

            override fun search(
                text: String,
                type: String?,
                limit: Int,
            ) = error("not used")
        }

    private val impact: ImpactUseCase =
        mock<ImpactUseCase>().also { useCase ->
            whenever(useCase.impact(any())).thenAnswer {
                val spec = it.arguments[0] as ImpactSpec
                val affected = impacts[spec.nodeId.id].orEmpty()
                ImpactResult(nodes.getValue(spec.nodeId.id), spec.depth, spec.direction, spec.minConfidence, false, affected, emptyMap())
            }
        }

    val policy =
        object : PolicyDecisionPoint {
            override fun decide(request: AuthzRequest): Decision = Decision(true, "test", "allowed")

            override fun filter(request: FilterRequest): FilterResult {
                filtered += request.items.map { it.id }
                val (hidden, shown) = request.items.partition { it.type in hiddenTypes }
                return FilterResult(shown.associate { it.id to redactions[it.type].orEmpty() }, hidden.map { it.id })
            }

            override fun agentAction(
                action: String,
                subject: Subject,
                facts: List<AgentFact>,
            ): AgentActionDecision = error("not used")

            override fun status() = PolicyStatus("sdlc-authz", "sdlc-authz-test", now, "wasm", "loaded", "closed", "bundled")
        }

    private val sources =
        object : SourceFreshnessUseCase {
            override fun lag() = listOf(SourceLag("github", Duration.ofHours(1), now, Duration.ofSeconds(90), false))
        }

    private val freshness =
        FactFreshness(FreshnessPolicy(Duration.ofDays(7), emptyMap(), registry.knownSources()), Clock.fixed(now, ZoneOffset.UTC))

    val renderers = listOf(MarkdownRenderer(registry, properties), JsonLdRenderer(registry, properties), JsonRenderer())

    val service: ContextPackService by lazy {
        ContextPackService(
            graphStore,
            registry,
            TraversalFilterBuilder(registry),
            impactQueries,
            SubgraphMapper(registry),
            freshness,
            PackRendering(
                selector = CandidateSelector(graphStore, registry, lookup, impact, properties),
                policy = policy,
                subjects = { Subject("copilot", SubjectKind.AGENT) },
                renderers = renderers,
                estimator = estimator,
                sources = sources,
                properties = properties,
                clock = Clock.fixed(now, ZoneOffset.UTC),
            ),
        )
    }

    fun render(request: PackRequest): RenderedPack = service.render(request)

    /** Answers a step as the adapter does: each edge of the step's types, in its direction, to a node of its types and within its set. */
    private fun answer(
        frontier: Collection<NodeKey>,
        step: NeighbourStep,
    ): Neighbours {
        val current = { edge: GraphEdge -> step.asOf != null || step.includeRetired || edge.provenance.validTo == null }
        val hops =
            frontier.flatMap { key ->
                edges
                    .filter { step.edgeTypes.isEmpty() || it.type in step.edgeTypes }
                    .filter { edge -> current(edge) && step.where.all { (name, value) -> edge.props[name] == value } }
                    .mapNotNull { edge ->
                        when {
                            step.direction != Direction.INCOMING && edge.from == key ->
                                IncidentEdge(edge, Direction.OUTGOING, nodes.getValue(edge.to.id))
                            step.direction != Direction.OUTGOING && edge.to == key ->
                                IncidentEdge(edge, Direction.INCOMING, nodes.getValue(edge.from.id))
                            else -> null
                        }
                    }.filter { step.nodeTypes.isEmpty() || it.other.type in step.nodeTypes }
                    .filter { step.within == null || it.other.id in step.within!! }
            }
        val sorted = hops.sortedWith(compareBy({ it.other.id }, { it.edge.type }))
        return Neighbours(sorted.take(step.limit), truncated = hops.size > step.limit)
    }
}
