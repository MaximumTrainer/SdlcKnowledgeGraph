package com.repodatagraph.adapter.out.render

import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.PropertyMode
import com.repodatagraph.domain.ontology.OntologyRegistry
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * The rules every rendering of a pack shares (#79, FR5), so Markdown and JSON-LD show the same
 * properties the same way: which a node shows, in the order the registry declares them, and how a
 * value is cut down to a line.
 */
object PackText {
    /** A value longer than this is cut, and ends in an ellipsis. */
    const val MAX_VALUE = 120

    /** An array shows this many elements, then how many more it held. */
    const val MAX_ELEMENTS = 5

    private const val ELLIPSIS = "…"

    /**
     * The properties [node] shows: with [PropertyMode.IDENTITY] none, its key says who it is; with
     * [PropertyMode.SUMMARY] its identity properties, then up to [summary] more in the order the
     * registry declares them; with [PropertyMode.ALL] every one, declared first, the rest by name.
     * A property with no value, or an empty list, says nothing and is left out.
     */
    fun properties(
        node: GraphNode,
        registry: OntologyRegistry,
        mode: PropertyMode,
        summary: Int,
    ): List<Pair<String, Any>> {
        if (mode == PropertyMode.IDENTITY) return emptyList()
        val type = registry.nodeType(node.type)
        val identity = type?.identity.orEmpty()
        val declared = type?.properties?.map { it.name }.orEmpty()
        val valued = node.props.filterValues(hasValue)
        val shown = identity.filter { it in valued }
        val rest = (declared.filter { it !in identity } + valued.keys.filter { it !in declared }.sorted()).filter { it in valued }
        val names = if (mode == PropertyMode.ALL) shown + rest else shown + rest.filter { it in declared }.take(summary)
        return names.map { it to valued.getValue(it)!! }
    }

    /** An edge's properties, as the registry declares them first and the rest by name. */
    fun edgeProperties(
        edge: GraphEdge,
        registry: OntologyRegistry,
    ): List<Pair<String, Any>> {
        val declared =
            registry
                .edgeType(edge.type)
                ?.properties
                ?.map { it.name }
                .orEmpty()
        val valued = edge.props.filterValues(hasValue)
        return (declared.filter { it in valued } + valued.keys.filter { it !in declared }.sorted()).map { it to valued.getValue(it)!! }
    }

    /** [value] on one line: an array as its first elements and how many more, anything over [MAX_VALUE] cut. */
    fun text(value: Any?): String {
        val text =
            when (value) {
                null -> ""
                is Collection<*> -> elements(value.toList())
                is Array<*> -> elements(value.toList())
                is Map<*, *> ->
                    value.entries
                        .sortedBy { it.key.toString() }
                        .joinToString(", ", "{", "}") { "${it.key}=${scalar(it.value)}" }
                else -> scalar(value)
            }
        return cut(text.replace('\n', ' ').replace('\r', ' '))
    }

    /** The JSON-LD value of a property: a scalar as JSON has it, a string cut, an array its first elements. */
    fun jsonValue(value: Any): Any =
        when (value) {
            is Collection<*> -> value.take(MAX_ELEMENTS).map { it?.let(::jsonValue) }
            is Number, is Boolean -> value
            else -> cut(text(value))
        }

    private fun elements(values: List<Any?>): String {
        val shown = values.take(MAX_ELEMENTS).joinToString(", ") { scalar(it) }
        return if (values.size > MAX_ELEMENTS) "[$shown, $ELLIPSIS +${values.size - MAX_ELEMENTS}]" else "[$shown]"
    }

    private fun scalar(value: Any?): String =
        when (value) {
            null -> ""
            is Instant -> value.toString()
            is TemporalAccessor -> value.toString()
            is Double, is Float -> BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
            else -> value.toString()
        }

    private val cut: (String) -> String = { text -> if (text.length > MAX_VALUE) text.take(MAX_VALUE - 1) + ELLIPSIS else text }

    private val hasValue: (Any?) -> Boolean = { value ->
        when (value) {
            null -> false
            is Collection<*> -> value.isNotEmpty()
            is String -> value.isNotBlank()
            else -> true
        }
    }

    /** A confidence or score with two decimals, as `conf=0.95` writes it. */
    fun decimal(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

    /** A number with no more decimals than it needs: 0.5, not 0.50. */
    fun plain(value: Double): String =
        BigDecimal(value.toString()).setScale(PLAIN_PLACES, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /** The most decimals [plain] writes. */
    private const val PLAIN_PLACES = 4

    /** A count with its thousands apart, as `1 842/2 000 tokens` writes it. */
    fun count(value: Int): String = String.format(Locale.ROOT, "%,d", value).replace(',', ' ')

    /** The day an instant falls on, in UTC. */
    fun day(instant: Instant): String = instant.atOffset(ZoneOffset.UTC).toLocalDate().toString()
}
