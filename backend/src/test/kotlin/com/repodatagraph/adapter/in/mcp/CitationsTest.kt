package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * What an agent should cite (#31 FR7, ADR-0016): every node and edge a result names, once, with where
 * it came from and how sure the graph is of it, read from whichever shape the API answered with.
 */
class CitationsTest {
    private val mapper = jacksonObjectMapper()

    private fun cite(json: String) =
        Citations.of(mapper.readTree(json)).map { mapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(it) }

    @Test
    fun `a node cites itself with its provenance`() {
        val cited =
            cite(
                """{"id": "Team:platform", "type": "Team", "key": "platform",
                   "provenance": {"sourceSystem": "github", "observedAt": "2026-09-01T00:00:00Z",
                                  "confidence": 1.0, "inferred": false, "stale": true}}""",
            )

        assertEquals(1, cited.size)
        assertEquals("Team:platform", cited[0].path("id").asText())
        assertEquals("github", cited[0].path("source").asText())
        assertEquals("2026-09-01T00:00:00Z", cited[0].path("observedAt").asText())
        assertEquals(1.0, cited[0].path("confidence").asDouble())
        assertEquals(true, cited[0].path("stale").asBoolean())
    }

    @Test
    fun `an impact cites every node it reached, and the path's confidence where the node carries none`() {
        val cited =
            cite(
                """{"root": {"id": "Repository:a", "type": "Repository", "key": "a"},
                   "affected": [{"node": {"id": "CloudResource:aws:x", "type": "CloudResource", "key": "aws:x"}, "confidence": 0.95,
                                 "inferred": true,
                                 "path": [{"edge": "OWNS_RESOURCE", "from": "Repository:a", "to": "CloudResource:aws:x"}]}]}""",
            )

        assertEquals(listOf("Repository:a", "CloudResource:aws:x"), cited.map { it.path("id").asText() })
        assertEquals(0.95, cited[1].path("confidence").asDouble())
        assertEquals(true, cited[1].path("inferred").asBoolean())
    }

    @Test
    fun `a context pack cites its nodes and edges by their stable ids, each once`() {
        val cited =
            cite(
                """{"start": {"id": "Repository:a", "type": "Repository", "provenance": {"source": "github", "confidence": 1.0, "inferred": false}},
                   "nodes": [{"id": "Team:t", "type": "Team", "provenance": {"source": "manual", "confidence": 1.0, "inferred": false}},
                             {"id": "Repository:a", "type": "Repository", "provenance": {"source": "github", "confidence": 1.0, "inferred": false}}],
                   "edges": [{"id": "OWNED_BY:Repository:a>Team:t", "type": "OWNED_BY", "from": "Repository:a", "to": "Team:t",
                              "provenance": {"source": "manual", "confidence": 1.0, "inferred": false}}]}""",
            )

        assertEquals(listOf("Repository:a", "Team:t", "OWNED_BY:Repository:a>Team:t"), cited.map { it.path("id").asText() })
        assertEquals("github", cited[0].path("source").asText())
    }

    @Test
    fun `an answer that names no node cites nothing`() {
        assertEquals(emptyList<Any>(), cite("""{"allow": false, "reasons": ["no"]}"""))
    }
}
