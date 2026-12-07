package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.JsonNode

/**
 * What an agent should cite from a result (#31 FR7, ADR-0016): every node and edge the result names,
 * once, in the order it names them, with the source that stated it, when, and how sure the graph is.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class Citation(
    val id: String,
    val source: String? = null,
    val observedAt: String? = null,
    val confidence: Double? = null,
    val inferred: Boolean? = null,
    val stale: Boolean? = null,
)

/**
 * Reads the citations out of any answer the API gives, whatever its shape: anything with an `id` of
 * the form `Type:key` (a node) or `TYPE:from>to` (an edge) is cited, with its provenance where it
 * carries one. A node reached along a path, such as an impact's affected node or an owner, carries no
 * provenance of its own; it is cited with the confidence of the path that reached it.
 */
object Citations {
    private val ID = Regex("^[A-Za-z][A-Za-z0-9_]*:.+")

    fun of(result: JsonNode?): List<Citation> {
        val found = LinkedHashMap<String, Citation>()
        if (result != null) walk(result, null, found)
        return found.values.toList()
    }

    private fun walk(
        node: JsonNode,
        path: Citation?,
        found: MutableMap<String, Citation>,
    ) {
        when {
            node.isArray -> node.forEach { walk(it, path, found) }
            node.isObject -> {
                val id =
                    node
                        .path("id")
                        .takeIf { it.isTextual }
                        ?.asText()
                        ?.takeIf(ID::matches)
                if (id != null) cite(id, node, path, found)
                // An entry that reached a node along a path lends the node its confidence.
                val reached =
                    if (id == null && node.has("confidence")) {
                        Citation("", confidence = number(node.path("confidence")), inferred = flag(node.path("inferred")))
                    } else {
                        null
                    }
                node.fields().forEach { (name, child) ->
                    if (name != "provenance") walk(child, reached, found)
                }
            }
        }
    }

    private fun cite(
        id: String,
        node: JsonNode,
        path: Citation?,
        found: MutableMap<String, Citation>,
    ) {
        val provenance = node.path("provenance")
        val citation =
            Citation(
                id = id,
                source = text(provenance.path("sourceSystem")) ?: text(provenance.path("source")),
                observedAt = text(provenance.path("observedAt")),
                confidence = number(provenance.path("confidence")) ?: number(node.path("confidence")) ?: path?.confidence,
                inferred = flag(provenance.path("inferred")) ?: flag(node.path("inferred")) ?: path?.inferred,
                stale = flag(provenance.path("stale")) ?: flag(node.path("stale")),
            )
        val earlier = found[id]
        found[id] =
            if (earlier == null) {
                citation
            } else {
                earlier.copy(
                    source = earlier.source ?: citation.source,
                    observedAt = earlier.observedAt ?: citation.observedAt,
                    confidence = earlier.confidence ?: citation.confidence,
                    inferred = earlier.inferred ?: citation.inferred,
                    stale = earlier.stale ?: citation.stale,
                )
            }
    }

    private fun text(node: JsonNode): String? = node.takeIf { it.isTextual }?.asText()

    private fun number(node: JsonNode): Double? = node.takeIf { it.isNumber }?.asDouble()

    private fun flag(node: JsonNode): Boolean? = node.takeIf { it.isBoolean }?.asBoolean()
}
