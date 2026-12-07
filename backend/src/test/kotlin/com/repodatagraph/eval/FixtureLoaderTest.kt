package com.repodatagraph.eval

import com.repodatagraph.domain.model.NodeKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

/** Fixtures are read from YAML into the nodes and relationships the graph store writes, provenance and all (#32 FR1, FR2). */
class FixtureLoaderTest {
    private val loader = FixtureLoader()

    private val core =
        loader.parse(
            "core",
            """
            nodes:
              - { type: Repository, key: github.com/acme/payments, props: { name: payments }, provenance: { source: github } }
              - { type: Team, key: payments-team, props: { name: payments-team } }
            edges:
              - { type: OWNED_BY, from: "Repository:github.com/acme/payments", to: payments-team, provenance: { source: github } }
            """.trimIndent(),
        )

    private val aws =
        loader.parse(
            "aws-prod",
            """
            nodes:
              - type: CloudResource
                key: "aws:arn:aws:lambda:eu-west-1:1:function:payments-api"
                props: { provider: aws, name: payments-api }
                provenance: { source: aws, observedAt: "2026-10-01T00:00:00Z" }
            edges:
              - type: OWNS_RESOURCE
                from: github.com/acme/payments
                to: "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"
                props: { rule: tag }
                provenance: { source: link-engine, confidence: 0.95, inferred: true }
            """.trimIndent(),
        )

    @Test
    fun `nodes keep their type, key, properties and stated provenance`() {
        val graph = loader.graph(listOf(core))
        val repository = graph.nodes.first()

        assertEquals(NodeKey("Repository", "github.com/acme/payments"), repository.key)
        assertEquals(mapOf("name" to "payments"), repository.props)
        assertEquals("github", repository.provenance.sourceSystem)
        assertEquals(1.0, repository.provenance.confidence)
        assertFalse(repository.provenance.inferred)
        assertEquals(FixtureLoader.SEEDED_AT, repository.provenance.ingestedAt)
    }

    @Test
    fun `a fact that names no source is the principal's own word`() {
        assertEquals(
            "manual",
            loader
                .graph(listOf(core))
                .nodes[1]
                .provenance.sourceSystem,
        )
    }

    @Test
    fun `an inferred relationship keeps its confidence, and an observed time is kept`() {
        val graph = loader.graph(listOf(core, aws))
        val owns = graph.edges.single { it.type == "OWNS_RESOURCE" }

        assertEquals(0.95, owns.provenance.confidence)
        assertTrue(owns.provenance.inferred)
        assertEquals("link-engine", owns.provenance.sourceSystem)
        assertEquals(mapOf("rule" to "tag"), owns.props)
        assertEquals(
            Instant.parse("2026-10-01T00:00:00Z"),
            graph.nodes
                .last()
                .provenance.observedAt,
        )
    }

    @Test
    fun `an end is a node id, or a key only one fixture node has, across every fixture in the set`() {
        val graph = loader.graph(listOf(core, aws))

        assertEquals(NodeKey("Team", "payments-team"), graph.edges.first().to)
        assertEquals(NodeKey("Repository", "github.com/acme/payments"), graph.edges.last().from)
        assertEquals(NodeKey("CloudResource", "aws:arn:aws:lambda:eu-west-1:1:function:payments-api"), graph.edges.last().to)
    }

    @Test
    fun `an end that names no fixture node is refused`() {
        val dangling = aws.plus(FixtureEdge("DEPENDS_ON", "github.com/acme/nowhere", "github.com/acme/payments"))

        assertThrows<IllegalStateException> { loader.graph(listOf(core, dangling)) }
    }

    @Test
    fun `a fixture that misspells a field is refused, not half read`() {
        assertThrows<Exception> { loader.parse("bad", "nodes:\n  - { type: Team, key: t, prop: { name: t } }\n") }
    }

    @Test
    fun `a relationship can be taken out of, or added to, a fixture`() {
        val without = aws.without { it.type == "OWNS_RESOURCE" }

        assertEquals(0, without.edges.size)
        assertEquals(1, without.plus(aws.edges.single()).edges.size)
    }
}
