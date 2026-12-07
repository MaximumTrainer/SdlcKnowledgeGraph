package com.repodatagraph.adapter.out.render

import com.repodatagraph.application.contextpack.PackFixtures
import com.repodatagraph.application.contextpack.PackGraph
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PropertyMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The Markdown a prompt is built on (#79, FR5), in exactly the shape the issue fixes: a header that
 * says what the pack is and what it used, a heading per node with its citation id, its properties,
 * provenance and redactions, each edge under the node it leaves, and what was not included.
 */
class MarkdownRendererTest {
    private fun graph() =
        PackGraph().apply {
            val payments = repository("payments")
            val team = team("payments-team")
            edge("OWNED_BY", payments, team)
            edge(
                "DEPENDS_ON",
                payments,
                repository("shared-lib"),
                mapOf("kind" to "library", "manifest" to "build.gradle.kts"),
                provenance(confidence = 0.95),
            )
        }

    private fun render(
        graph: PackGraph = graph(),
        include: PackInclude = PackInclude(),
        budget: PackBudget = PackBudget(maxTokens = 2000),
        selection: PackSelection = PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1),
        asOf: Instant? = null,
    ): String = graph.render(PackRequest(selection, budget, 0.5, include, PackFormat.MARKDOWN, asOf)).body

    @Test
    fun `a pack is written in exactly the shape the issue fixes`() {
        val body = render()

        val expected =
            """
            # Context pack (1 anchor, depth 1, asOf current, ${body.lineSequence().first().substringAfter(
                "current, ",
            ).substringBefore('/')}/2 000 tokens)
            ## [n1] Repository github.com/acme/payments  (anchor)
            - host: github.com · org: acme · name: payments · defaultBranch: main
            - prov: github conf=1.00 seen=2026-09-01
            - [e1] OWNED_BY → [n2] Team payments-team  (conf=1.00, src=github)
            - [e2] DEPENDS_ON{kind=library, manifest=build.gradle.kts} → [n3] Repository github.com/acme/shared-lib  (conf=0.95, inferred, src=github)
            ## [n2] Team payments-team
            - name: payments-team · email: payments-team@acme.example
            - prov: github conf=1.00 seen=2026-09-01
            ## [n3] Repository github.com/acme/shared-lib
            - host: github.com · org: acme · name: shared-lib · defaultBranch: main
            - prov: github conf=1.00 seen=2026-09-01

            """.trimIndent()
        assertEquals(expected, body)
    }

    @Test
    fun `the header names a template, the instant asked about, and a budget of bytes or nodes`() {
        val template =
            render(
                selection = PackSelection.Template(NodeKey.parse(PackFixtures.PAYMENTS), "change-impact"),
                budget = PackBudget(maxNodes = 5),
                asOf = Instant.parse("2026-09-10T00:00:00Z"),
            )
        assertEquals(
            "# Context pack (1 anchor, template change-impact, asOf 2026-09-10T00:00:00Z, 1/5 nodes)",
            template.lineSequence().first(),
        )

        val bytes = render(budget = PackBudget(maxBytes = 4096))
        assertTrue(Regex("""^# Context pack \(1 anchor, depth 1, asOf current, \d+/4 096 bytes\)$""").matches(bytes.lineSequence().first()))
    }

    @Test
    fun `identity shows no properties, all shows every one, and provenance can be left out`() {
        val identity = render(include = PackInclude(provenance = false, properties = PropertyMode.IDENTITY))
        assertFalse("host:" in identity)
        assertFalse("prov:" in identity)
        assertFalse("(conf=" in identity)

        val graph =
            graph().apply {
                val payments = nodes.getValue(PackFixtures.PAYMENTS)
                nodes[payments.id] = payments.copy(props = payments.props + ("zeta" to "last"))
            }
        assertTrue("zeta: last" in render(graph, PackInclude(properties = PropertyMode.ALL)))
        assertFalse("zeta" in render(graph, PackInclude(properties = PropertyMode.SUMMARY)), "summary shows only declared properties")
    }

    @Test
    fun `a long value is cut with an ellipsis and an array shows five elements and how many more`() {
        val graph =
            graph().apply {
                val payments = nodes.getValue(PackFixtures.PAYMENTS)
                nodes[payments.id] = payments.copy(props = payments.props + ("description" to "d".repeat(200)))
                val team = nodes.getValue("Team:payments-team")
                edges[0] = edges[0].copy(props = mapOf("pathPatterns" to (1..8).map { "/p$it/" }))
                nodes[team.id] = team
            }

        val body = render(graph, PackInclude(properties = PropertyMode.ALL))

        assertTrue("description: ${"d".repeat(119)}…" in body, body)
        assertTrue("OWNED_BY{pathPatterns=[/p1/, /p2/, /p3/, /p4/, /p5/, … +3]}" in body, body)
    }

    @Test
    fun `a fact that has ended is marked so when retired facts are asked for`() {
        val graph =
            graph().apply {
                val old = repository("old")
                val ended = provenance(validTo = Instant.parse("2026-09-05T00:00:00Z"))
                edge("DEPENDS_ON", nodes.getValue(PackFixtures.PAYMENTS), old, mapOf("kind" to "api"), ended)
            }

        assertFalse("github.com/acme/old" in render(graph))
        assertTrue("retired 2026-09-05)" in render(graph, PackInclude(retired = true)), render(graph, PackInclude(retired = true)))
    }

    @Test
    fun `a stub on an incoming edge reads by the edge's inverse name`() {
        val graph = graph().apply { edge("DEPENDS_ON", repository("web"), nodes.getValue(PackFixtures.PAYMENTS), mapOf("kind" to "api")) }

        val body = render(graph, PackInclude(stubs = true), PackBudget(maxNodes = 1))

        val stub = Regex("""- \[e\d+] DEPENDED_ON_BY\{kind=api} → Repository github.com/acme/web \[not included, score 0\.\d\d]""")
        assertTrue(stub.containsMatchIn(body), body)
        assertTrue("## Not included\n- 2 over budget (best: " in body, body)
    }
}
