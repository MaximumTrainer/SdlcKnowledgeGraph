package com.repodatagraph.adapter.out.render

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.application.contextpack.PackFixtures
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * A pack as JSON (#79, FR1) is the answer #96 gave, field for field, so a caller of #96 reads what it
 * read before, with each node's and edge's citation id, each node's relevance, the stubs when asked
 * for, and the manifest added.
 */
class JsonRendererTest {
    private val mapper = ObjectMapper()

    private fun render(request: PackRequest): JsonNode = mapper.readTree(PackFixtures.payments().render(request).body)

    private val template =
        PackRequest(
            PackSelection.Template(NodeKey.parse(PackFixtures.PAYMENTS), "change-impact"),
            PackBudget(maxNodes = 2, nodesOnly = true),
            format = PackFormat.JSON,
        )

    @Test
    fun `a template pack is #96's answer, its start apart from its nodes`() {
        val body = render(template)

        assertEquals(
            listOf("template", "budget", "scoring", "start", "reached", "truncated", "cut", "nodes", "edges", "manifest"),
            body.fieldNames().asSequence().toList(),
        )
        assertEquals("change-impact", body.path("template").asText())
        assertEquals(2, body.path("budget").asInt())
        assertEquals("1", body.path("scoring").path("version").asText())
        assertEquals(PackFixtures.PAYMENTS, body.path("start").path("id").asText())
        assertEquals(0, body.path("start").path("distance").asInt())
        assertEquals(4, body.path("reached").asInt())
        assertTrue(body.path("truncated").asBoolean())
        assertEquals(2, body.path("cut").asInt())
        assertEquals(2, body.path("nodes").size())
        assertFalse(body.path("nodes").any { it.path("id").asText() == PackFixtures.PAYMENTS })
    }

    @Test
    fun `each node and edge has #96's fields, and a citation id`() {
        val body = render(template)
        val node = body.path("nodes").first()

        listOf("cite", "id", "type", "key", "label", "anchor", "distance", "confidence", "inferred")
            .plus(listOf("relevance", "score", "tier", "props", "via", "provenance"))
            .forEach { assertTrue(node.has(it), it) }
        assertEquals("n2", node.path("cite").asText())
        assertEquals("github", node.path("provenance").path("source").asText())
        val edge = body.path("edges").first()
        listOf("cite", "id", "type", "inverse", "from", "to", "props", "provenance").forEach { assertTrue(edge.has(it), it) }
        assertEquals("e1", edge.path("cite").asText())
    }

    @Test
    fun `a pack around anchors names them and its depth, and says asOf when asked`() {
        val body =
            render(
                PackRequest(
                    PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1),
                    PackBudget(maxTokens = 4000),
                    0.5,
                    PackInclude(stubs = true),
                    PackFormat.JSON,
                    Instant.parse("2026-09-02T00:00:00Z"),
                ),
            )

        assertEquals(listOf(PackFixtures.PAYMENTS), body.path("anchors").map { it.asText() })
        assertEquals(1, body.path("depth").asInt())
        assertEquals(4000, body.path("budget").path("maxTokens").asInt())
        assertEquals("2026-09-02T00:00:00Z", body.path("asOf").asText())
        assertTrue(body.path("stubs").isArray)
        assertTrue(
            body
                .path("nodes")
                .first()
                .path("anchor")
                .asBoolean(),
        )
        assertEquals(
            1,
            body
                .path("manifest")
                .path("excluded")
                .path("belowConfidence")
                .asInt(),
        )
    }
}
