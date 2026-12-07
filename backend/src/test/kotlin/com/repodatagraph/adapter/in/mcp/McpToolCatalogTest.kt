package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.domain.ontology.NodeTypeDef
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.ontology.PropertyDef
import com.repodatagraph.domain.ontology.PropertyType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.springframework.core.io.DefaultResourceLoader

/**
 * The drift test (#97 FR-1): the tool list the API serves is the committed manifest, and the manifest
 * is the registry the API loaded. `ontologyDriftCheck` holds the file to the YAML at build time; this
 * holds it to the registry as the application reads it, which is what refuses to start a build whose
 * tools and types have parted.
 */
class McpToolCatalogTest {
    private val mapper = jacksonObjectMapper()
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val catalog = McpToolCatalog.load(DefaultResourceLoader().getResource(McpToolCatalog.LOCATION), mapper)

    @Test
    fun `the committed manifest is the registry the application loads`() {
        assertDoesNotThrow { catalog.verify(registry) }
        assertEquals(registry.version, catalog.ontologyVersion)
    }

    @Test
    fun `every type a person may write has an upsert tool carrying its properties, and nothing else does`() {
        val writable = registry.allNodeTypes().filterNot { it.meta }
        assertEquals(writable.map { "upsert_${it.name}" }, catalog.tools.filter { it.nodeType != null }.map { it.name })
        writable.forEach { type ->
            val tool = catalog.tool("upsert_${type.name}")!!

            @Suppress("UNCHECKED_CAST")
            val props = (tool.inputSchema["properties"] as Map<String, Any?>)["props"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            assertEquals(type.properties.map { it.name }.toSet(), (props["properties"] as Map<String, Any?>).keys, type.name)
        }
    }

    @Test
    fun `every read tool the manifest lists is one the API can answer`() {
        assertEquals(
            McpToolCalls.READ_TOOLS,
            catalog.tools
                // The run tools (#78) write the ledger, and are not reads.
                .filter { it.nodeType == null && it.requiresRole == null && it.name !in McpToolCalls.RUN_TOOLS }
                .map { it.name }
                .toSet(),
        )
    }

    @Test
    fun `propose_fact is the one tool that needs a role, agent-curator (#74)`() {
        assertEquals(
            listOf("propose_fact" to "agent-curator"),
            catalog.tools.filter { it.requiresRole != null }.map { it.name to it.requiresRole },
        )
    }

    @Test
    fun `a type the registry gained but the manifest lacks stops the application, naming the tool`() {
        val grown =
            registry.with(
                NodeTypeDef("Runbook", "A runbook.", listOf("name"), listOf(PropertyDef("name", PropertyType.STRING, true))),
            )

        val failure = assertThrows<IllegalStateException> { catalog.verify(grown) }

        assertTrue(failure.message!!.contains("upsert_Runbook"), failure.message)
        assertTrue(failure.message!!.contains("generateOntology"), failure.message)
    }

    @Test
    fun `a property the registry gained stops the application too`() {
        val service = registry.nodeType("Service")!!
        val grown =
            registry.with(service.copy(properties = service.properties + PropertyDef("owner", PropertyType.STRING, false, "Who runs it")))

        val failure = assertThrows<IllegalStateException> { catalog.verify(grown) }

        assertTrue(failure.message!!.contains("upsert_Service"), failure.message)
    }

    /** The registry with [type] added, or replacing the type of its name. */
    private fun OntologyRegistry.with(type: NodeTypeDef): OntologyRegistry =
        OntologyRegistry(
            version = version,
            nodeTypes = allNodeTypes().filterNot { it.name == type.name } + type,
            edgeTypes = allEdgeTypes(),
            provenance = provenance,
            sources = sources,
            environments = environments,
            templates = templates,
        )
}
