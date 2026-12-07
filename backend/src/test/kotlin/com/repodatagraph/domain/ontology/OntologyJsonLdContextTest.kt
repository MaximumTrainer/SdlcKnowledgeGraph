package com.repodatagraph.domain.ontology

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader

/**
 * The ontology as a JSON-LD context (#79, FR6): every node type a class, every edge type a link to a
 * node id, every inverse the same link read backwards, all under `urn:sdlc:`.
 */
class OntologyJsonLdContextTest {
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()

    @Suppress("UNCHECKED_CAST")
    private val document = OntologyJsonLdContext.document(registry)["@context"] as Map<String, Any?>

    @Test
    fun `every node type is a class and every edge type a link, under one vocabulary`() {
        assertEquals("urn:sdlc:", document["@vocab"])
        assertEquals("urn:sdlc:", document["sdlc"])
        registry.allNodeTypes().forEach { assertEquals("sdlc:${it.name}", document[it.name], it.name) }
        registry.allEdgeTypes().forEach { assertEquals(mapOf("@id" to "sdlc:${it.name}", "@type" to "@id"), document[it.name], it.name) }
    }

    @Test
    fun `an inverse reads its edge backwards`() {
        assertEquals(mapOf("@reverse" to "sdlc:OWNED_BY", "@type" to "@id"), document["OWNS"])
        assertEquals(mapOf("@reverse" to "sdlc:DEPENDS_ON", "@type" to "@id"), document["DEPENDED_ON_BY"])
    }

    @Test
    fun `a pack's context holds only the terms it uses, in the registry's order, without inverses`() {
        val context = OntologyJsonLdContext.context(registry, listOf("Team", "Repository"), listOf("OWNED_BY"))

        assertEquals(listOf("@vocab", "sdlc", "Repository", "Team", "OWNED_BY"), context.keys.toList())
        assertFalse("OWNS" in context)
    }

    @Test
    fun `a node's id is its graph id under the prefix`() {
        assertEquals("sdlc:Team:payments-team", OntologyJsonLdContext.nodeId("Team:payments-team"))
        assertTrue(OntologyJsonLdContext.nodeId("Repository:github.com/acme/x").startsWith("sdlc:Repository:"))
    }
}
