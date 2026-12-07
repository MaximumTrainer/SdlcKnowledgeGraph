package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.repodatagraph.domain.ontology.NodeTypeDef
import com.repodatagraph.domain.ontology.OntologyRegistry
import org.springframework.core.io.Resource

/** One tool as the manifest describes it. */
data class McpTool(
    val name: String,
    val title: String,
    val description: String,
    val inputSchema: Map<String, Any?>,
    val annotations: Map<String, Any?> = emptyMap(),
    /** The node type an upsert tool writes; null for a read tool. */
    val nodeType: String? = null,
    /**
     * A role the caller must hold to be offered the tool or call it (#74): `propose_fact` is an
     * agent-curator's. Null for a tool every caller is offered, the API deciding each call.
     */
    val requiresRole: String? = null,
) {
    fun offeredTo(caller: McpCaller): Boolean = requiresRole == null || caller.roles.orEmpty().contains(requiresRole)
}

/**
 * The MCP tools the API serves (#97 FR-1, ADR-0021): `mcp/tools.json`, which `generateOntology`
 * writes from the registry and `ontologyDriftCheck` holds to it at build time.
 *
 * [verify] holds it to the registry the application actually loaded, and the application refuses to
 * start while they differ: a type, property or enum value an agent could not reach, or one it would
 * be offered that the API no longer has, is a build that was not regenerated.
 */
class McpToolCatalog(
    val ontologyVersion: String,
    val tools: List<McpTool>,
) {
    private val byName = tools.associateBy { it.name }

    fun tool(name: String): McpTool? = byName[name]

    /** @throws IllegalStateException naming every tool that no longer matches [registry]. */
    fun verify(registry: OntologyRegistry) {
        val problems = mutableListOf<String>()
        if (ontologyVersion != registry.version) {
            problems += "the manifest was generated from ontology $ontologyVersion, the registry is ${registry.version}"
        }
        val writable = registry.allNodeTypes().filterNot { it.meta }
        val expected = writable.map { "upsert_${it.name}" }
        val actual = tools.filter { it.nodeType != null }.map { it.name }
        (expected - actual.toSet()).forEach { problems += "$it is missing" }
        (actual - expected.toSet()).forEach { problems += "$it names no type a person may write" }
        writable.forEach { type -> byName["upsert_${type.name}"]?.let { problems += upsertProblems(it, type) } }
        problems += enumProblems("get_node", "type", registry.allNodeTypes().map { it.name })
        problems += enumProblems("list_edges", "edgeType", registry.allEdgeTypes().map { it.name })
        problems += enumProblems("context_pack", "template", registry.templates.map { it.name })
        check(problems.isEmpty()) {
            "The MCP tool manifest $LOCATION does not match the ontology registry: ${problems.joinToString("; ")}. " +
                "Run ./gradlew generateOntology and commit the result."
        }
    }

    /** Where an upsert tool's `props` differ from the type's properties, required flags and enums. */
    private fun upsertProblems(
        tool: McpTool,
        type: NodeTypeDef,
    ): List<String> {
        val props = props(tool)

        @Suppress("UNCHECKED_CAST")
        val properties = (props["properties"] as? Map<String, Map<String, Any?>>).orEmpty()
        val declared = type.properties.map { it.name }
        val problems = mutableListOf<String>()
        if (properties.keys !=
            declared.toSet()
        ) {
            problems += "${tool.name} offers ${properties.keys.sorted()}, the registry has ${declared.sorted()}"
        }
        val required = (props["required"] as? List<*>).orEmpty().toSet()
        if (required !=
            type.requiredProperties().map { it.name }.toSet()
        ) {
            problems += "${tool.name} requires $required, which the registry does not"
        }
        type.properties.filter { it.name in properties }.forEach { property ->
            val offered = (properties.getValue(property.name)["enum"] as? List<*>)?.map { it.toString() }
            val allowed = property.enum?.takeIf { it.isNotEmpty() }
            if (offered != allowed) problems += "${tool.name}.${property.name} offers $offered, the registry allows $allowed"
        }
        return problems
    }

    private fun enumProblems(
        tool: String,
        argument: String,
        names: List<String>,
    ): List<String> {
        val offered = enumOf(tool, argument) ?: return emptyList()
        return if (offered == names) emptyList() else listOf("$tool offers $argument $offered, the registry has $names")
    }

    @Suppress("UNCHECKED_CAST")
    private fun props(tool: McpTool): Map<String, Any?> =
        ((tool.inputSchema["properties"] as? Map<String, Any?>)?.get("props") as? Map<String, Any?>).orEmpty()

    @Suppress("UNCHECKED_CAST")
    private fun enumOf(
        tool: String,
        argument: String,
    ): List<String>? {
        val properties = byName[tool]?.inputSchema?.get("properties") as? Map<String, Map<String, Any?>> ?: return null
        return (properties[argument]?.get("enum") as? List<*>)?.map { it.toString() }
    }

    private data class Manifest(
        val ontologyVersion: String,
        val tools: List<McpTool>,
    )

    companion object {
        const val LOCATION = "classpath:mcp/tools.json"

        fun load(
            resource: Resource,
            objectMapper: ObjectMapper,
        ): McpToolCatalog {
            val manifest = resource.inputStream.use { objectMapper.readValue<Manifest>(it) }
            return McpToolCatalog(manifest.ontologyVersion, manifest.tools)
        }
    }
}
