package com.repodatagraph.adapter.out.render

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.application.contextpack.PackFixtures
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A pack as JSON-LD (#79, FR6): its `@context` the ontology's cut to the terms it uses, each node in
 * `@graph` under `sdlc:<Type>:<key>` with its citation id, properties and `prov`, each edge an
 * IRI-valued property of the node it leaves, and the manifest as `sdlc:manifest`.
 */
class JsonLdRendererTest {
    private val mapper = ObjectMapper()
    private val graph = PackFixtures.payments()
    private val selection = PackSelection.Anchors(listOf(PackFixtures.PAYMENTS), depth = 1)

    private fun render(include: PackInclude = PackInclude()) =
        mapper.readTree(
            graph
                .render(PackRequest(selection, PackBudget(maxTokens = 2000), 0.5, include, PackFormat.JSONLD))
                .body,
        )

    @Test
    fun `the context resolves every term the pack uses, and only those`() {
        val context = render().path("@context")

        assertEquals("urn:sdlc:", context.path("@vocab").asText())
        assertEquals("sdlc:Repository", context.path("Repository").asText())
        assertEquals("sdlc:OWNED_BY", context.path("OWNED_BY").path("@id").asText())
        assertEquals("@id", context.path("DEPENDS_ON").path("@type").asText())
        assertTrue(context.path("Deployment").isMissingNode, "a type the pack does not hold is not in its context")
    }

    @Test
    fun `each node is under its sdlc id with its citation, properties and provenance, and its edges as links`() {
        val anchor = render().path("@graph").first()

        assertEquals("sdlc:${PackFixtures.PAYMENTS}", anchor.path("@id").asText())
        assertEquals("Repository", anchor.path("@type").asText())
        assertEquals("n1", anchor.path("cite").asText())
        assertTrue(anchor.path("anchor").asBoolean())
        assertEquals("payments", anchor.path("name").asText())
        assertEquals("github", anchor.path("prov").path("src").asText())
        assertEquals("2026-09-01", anchor.path("prov").path("seen").asText())
        assertEquals(listOf("sdlc:Team:payments-team"), anchor.path("OWNED_BY").map { it.asText() })
    }

    @Test
    fun `the manifest is sdlc-manifest, with what every citation id stands for and nothing of the moment`() {
        val manifest = render().path("sdlc:manifest")

        assertEquals(
            PackFixtures.PAYMENTS,
            manifest
                .path("citations")
                .path("n1")
                .path("id")
                .asText(),
        )
        assertEquals(
            "OWNED_BY",
            manifest
                .path("citations")
                .path("e1")
                .path("type")
                .asText(),
        )
        assertTrue(manifest.path("generatedAt").isMissingNode)
        assertTrue(manifest.path("packHash").isMissingNode)
    }

    @Test
    fun `provenance can be left out`() {
        assertFalse(render(PackInclude(provenance = false)).path("@graph").any { it.has("prov") })
    }
}
