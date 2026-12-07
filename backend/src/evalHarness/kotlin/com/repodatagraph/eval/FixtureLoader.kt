package com.repodatagraph.eval

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/** Where a fixture fact came from, as `eval/fixtures/<scenario>.yaml` states it. */
data class FixtureProvenance(
    val source: String = Provenance.MANUAL,
    val confidence: Double = Provenance.FULL_CONFIDENCE,
    val inferred: Boolean = false,
    val observedAt: String? = null,
)

data class FixtureNode(
    val type: String,
    val key: String,
    val props: Map<String, Any?> = emptyMap(),
    val provenance: FixtureProvenance = FixtureProvenance(),
)

/** A relationship; each end is a node id (`Type:key`), or a key only one fixture node has. */
data class FixtureEdge(
    val type: String,
    val from: String,
    val to: String,
    val props: Map<String, Any?> = emptyMap(),
    val provenance: FixtureProvenance = FixtureProvenance(),
)

/** One scenario's nodes and relationships. */
data class Fixture(
    val name: String,
    val nodes: List<FixtureNode> = emptyList(),
    val edges: List<FixtureEdge> = emptyList(),
) {
    /** This fixture without the relationships [drop] matches, for a scenario that removes one. */
    fun without(drop: (FixtureEdge) -> Boolean): Fixture = copy(edges = edges.filterNot(drop))

    fun plus(edge: FixtureEdge): Fixture = copy(edges = edges + edge)
}

/** The graph a set of fixtures describes, as the store takes it. */
data class SeedGraph(
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
)

/**
 * Reads the golden fixtures (#32 FR1) and turns them into the nodes and relationships the graph store
 * writes (FR2): never through a connector, so what is seeded is exactly what the file says.
 *
 * Every fact is stamped with the provenance its fixture gives, at a fixed instant unless it names one,
 * so two runs seed the same graph.
 */
class FixtureLoader(
    private val directory: Path? = null,
) {
    private val yaml = ObjectMapper(YAMLFactory()).registerKotlinModule().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)

    /** `<directory>/<name>.yaml`. */
    fun load(name: String): Fixture {
        val file = checkNotNull(directory) { "no fixture directory" }.resolve("$name.yaml")
        check(Files.isRegularFile(file)) { "no fixture $name at $file" }
        return parse(name, Files.readString(file))
    }

    fun parse(
        name: String,
        text: String,
    ): Fixture {
        val body = yaml.readValue<Body>(text)
        return Fixture(name, body.nodes, body.edges)
    }

    /** The nodes and relationships [fixtures] describe together; a relationship may reach into another fixture. */
    fun graph(fixtures: List<Fixture>): SeedGraph {
        val nodes = fixtures.flatMap { it.nodes }
        val ids = nodes.map { NodeKey(it.type, it.key).id }.toSet()
        val byKey = nodes.groupBy { it.key }

        fun resolve(reference: String): NodeKey =
            when {
                reference in ids -> NodeKey.parse(reference)
                byKey[reference]?.size == 1 -> byKey.getValue(reference).single().let { NodeKey(it.type, it.key) }
                else -> error("fixture relationship end '$reference' names no single fixture node")
            }
        return SeedGraph(
            nodes = nodes.map { GraphNode(NodeKey(it.type, it.key), it.props, provenance(it.provenance)) },
            edges =
                fixtures.flatMap { it.edges }.map {
                    GraphEdge(it.type, resolve(it.from), resolve(it.to), it.props, provenance(it.provenance))
                },
        )
    }

    private fun provenance(stated: FixtureProvenance): Provenance {
        val at = stated.observedAt?.let(Instant::parse) ?: SEEDED_AT
        return Provenance(
            sourceSystem = stated.source,
            ingestedAt = SEEDED_AT,
            observedAt = at,
            confidence = stated.confidence,
            inferred = stated.inferred,
            validFrom = minOf(at, SEEDED_AT),
        )
    }

    private data class Body(
        val nodes: List<FixtureNode> = emptyList(),
        val edges: List<FixtureEdge> = emptyList(),
    )

    companion object {
        /** When every fixture fact is said to have been ingested. */
        val SEEDED_AT: Instant = Instant.parse("2026-11-01T00:00:00Z")
    }
}
