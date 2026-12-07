package com.repodatagraph.domain.model

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import java.time.Instant
import java.time.format.DateTimeParseException

/** How a context pack is written out (#79, FR1): Markdown for a prompt, JSON-LD for a linked-data tool, JSON for a program. */
enum class PackFormat(
    val wire: String,
    val mediaType: String,
) {
    MARKDOWN("markdown", "text/markdown"),
    JSONLD("jsonld", "application/ld+json"),
    JSON("json", "application/json"),
    ;

    companion object {
        /** The format named, JSON when none is: what `POST /api/v1/context-pack` answered before it could render (#96). */
        fun parse(value: String?): PackFormat {
            val name = value?.trim()?.lowercase()?.ifEmpty { null } ?: return JSON
            return entries.firstOrNull { it.wire == name }
                ?: throw InvalidQueryParameterException("format", "format must be markdown, jsonld or json, was '$value'")
        }
    }
}

/** Which properties of a node a rendering shows (#79, FR5): none beyond its key, its identity and a few more, or all. */
enum class PropertyMode(
    val wire: String,
) {
    IDENTITY("identity"),
    SUMMARY("summary"),
    ALL("all"),
    ;

    companion object {
        fun parse(value: Any?): PropertyMode {
            val name =
                value
                    ?.toString()
                    ?.trim()
                    ?.lowercase()
                    ?.ifEmpty { null } ?: return SUMMARY
            return entries.firstOrNull { it.wire == name }
                ?: throw InvalidQueryParameterException(
                    "include.properties",
                    "include.properties must be identity, summary or all, was '$value'",
                )
        }
    }
}

/**
 * What a rendering carries beside each node's key (#79, FR1): its provenance in one line, which of
 * its properties, the facts that have ended (only where no `asOf` is given), and a stub for each edge
 * to a node the pack left out.
 */
data class PackInclude(
    val provenance: Boolean = true,
    val properties: PropertyMode = PropertyMode.SUMMARY,
    val retired: Boolean = false,
    val stubs: Boolean = false,
)

/**
 * How much a pack may hold (#79, FR1): nodes, estimated tokens or bytes of the rendered body, any
 * of them and at least one. [nodesOnly] says the budget was given as a bare number of nodes, as #96
 * takes it, so the JSON answer can say it back the way it came.
 */
data class PackBudget(
    val maxNodes: Int? = null,
    val maxTokens: Int? = null,
    val maxBytes: Int? = null,
    val nodesOnly: Boolean = false,
) {
    init {
        if (maxNodes == null && maxTokens == null && maxBytes == null) {
            throw InvalidQueryParameterException(BUDGET, "budget needs at least one of maxTokens, maxBytes or maxNodes")
        }
        maxNodes?.let { bounded(if (nodesOnly) BUDGET else "$BUDGET.maxNodes", it, MAX_NODES) }
        maxTokens?.let { bounded("$BUDGET.maxTokens", it, Int.MAX_VALUE) }
        maxBytes?.let { bounded("$BUDGET.maxBytes", it, Int.MAX_VALUE) }
    }

    companion object {
        const val BUDGET = "budget"

        /** The most nodes a pack may hold, as #96 bounds it. */
        const val MAX_NODES = 500

        private fun bounded(
            field: String,
            value: Int,
            max: Int,
        ) {
            if (value < 1 || value > max) {
                val bound = if (max == Int.MAX_VALUE) "at least 1" else "between 1 and $max"
                throw InvalidQueryParameterException(field, "${field.substringAfter('.')} must be $bound, was $value")
            }
        }

        /** A budget as a request body gives it: a bare number of nodes (#96), or `{maxTokens, maxBytes, maxNodes}` (#79). */
        fun of(value: Any?): PackBudget =
            when (value) {
                null -> throw InvalidQueryParameterException(
                    BUDGET,
                    "budget is required: the most nodes the pack may hold, between 1 and $MAX_NODES, or {maxTokens, maxBytes, maxNodes}",
                )
                is Number -> PackBudget(maxNodes = whole(BUDGET, value), nodesOnly = true)
                is Map<*, *> -> {
                    val unknown = value.keys.map { it.toString() } - setOf("maxTokens", "maxBytes", "maxNodes")
                    if (unknown.isNotEmpty()) {
                        throw InvalidQueryParameterException(
                            "$BUDGET.${unknown.first()}",
                            "budget has no field ${unknown.first()}",
                        )
                    }
                    PackBudget(
                        maxNodes = value["maxNodes"]?.let { whole("$BUDGET.maxNodes", it) },
                        maxTokens = value["maxTokens"]?.let { whole("$BUDGET.maxTokens", it) },
                        maxBytes = value["maxBytes"]?.let { whole("$BUDGET.maxBytes", it) },
                    )
                }
                else -> throw InvalidQueryParameterException(BUDGET, "budget must be a number of nodes or {maxTokens, maxBytes, maxNodes}")
            }

        private fun whole(
            field: String,
            value: Any,
        ): Int {
            val number =
                value as? Number ?: throw InvalidQueryParameterException(field, "${field.substringAfter('.')} must be a whole number")
            if (number.toDouble() != number.toLong().toDouble() || number.toLong() !in Int.MIN_VALUE..Int.MAX_VALUE) {
                throw InvalidQueryParameterException(field, "${field.substringAfter('.')} must be a whole number, was $number")
            }
            return number.toInt()
        }
    }
}

/** Which subgraph a pack is cut from: a registry template's walk from one node (#96), or the neighbourhood of anchors (#79). */
sealed interface PackSelection {
    /** #96: [template] walked from [startId]. */
    data class Template(
        val startId: NodeKey,
        val template: String,
    ) : PackSelection

    /**
     * #79, FR2: the union of each anchor's neighbourhood within [depth] hops in [direction], along
     * [edgeTypes] and to [nodeTypes] where those are given, and with [includeImpact] the nodes a
     * change to each anchor reaches (#21). An anchor is a node id, or any identifier
     * `GET /api/v1/resolve` turns into one.
     */
    data class Anchors(
        val anchors: List<String>,
        val depth: Int = DEFAULT_DEPTH,
        val direction: Direction = Direction.BOTH,
        val edgeTypes: Set<String> = emptySet(),
        val nodeTypes: Set<String> = emptySet(),
        val includeImpact: Boolean = false,
    ) : PackSelection {
        init {
            if (anchors.size !in 1..MAX_ANCHORS) {
                throw InvalidQueryParameterException(ANCHORS, "anchors must name between 1 and $MAX_ANCHORS nodes, was ${anchors.size}")
            }
            if (anchors.any { it.isBlank() }) throw InvalidQueryParameterException(ANCHORS, "anchors must not hold a blank id")
            if (depth !in 1..MAX_DEPTH) throw InvalidQueryParameterException("depth", "depth must be between 1 and $MAX_DEPTH, was $depth")
        }
    }

    companion object {
        const val ANCHORS = "anchors"
        const val MAX_ANCHORS = 10
        const val DEFAULT_DEPTH = 2
        const val MAX_DEPTH = 3
    }
}

/**
 * A context pack as asked for (#79, FR1; #96): which subgraph, how much of it, and how to write it.
 * [minConfidence] drops a node whose best path is less sure; a template's walk keeps everything it
 * reaches unless one is given.
 */
data class PackRequest(
    val selection: PackSelection,
    val budget: PackBudget,
    val minConfidence: Double = 0.0,
    val include: PackInclude = PackInclude(),
    val format: PackFormat = PackFormat.JSON,
    val asOf: Instant? = null,
) {
    init {
        if (minConfidence.isNaN() || minConfidence !in 0.0..1.0) {
            throw InvalidQueryParameterException("minConfidence", "minConfidence must be between 0.0 and 1.0, was $minConfidence")
        }
    }

    /** The fields of a request body as they arrived, before anything is checked. */
    data class Fields(
        val startId: String? = null,
        val template: String? = null,
        val anchors: List<String>? = null,
        val depth: Int? = null,
        val direction: String? = null,
        val edgeTypes: List<String>? = null,
        val nodeTypes: List<String>? = null,
        val minConfidence: Double? = null,
        val budget: Any? = null,
        val format: String? = null,
        val include: Map<String, Any?>? = null,
        val asOf: String? = null,
        val includeImpact: Boolean? = null,
    )

    companion object {
        /** The default for a pack around anchors (#79, FR1); a template's walk keeps all it reaches (#96). */
        const val ANCHOR_MIN_CONFIDENCE = 0.5

        /**
         * Reads a request body, refusing the first field that is missing or out of bounds by name. A
         * body names either a template and its start (#96) or anchors (#79), never both.
         */
        fun of(fields: Fields): PackRequest {
            val anchored = fields.anchors != null
            if (anchored && (fields.startId != null || fields.template != null)) {
                throw InvalidQueryParameterException(PackSelection.ANCHORS, "name anchors, or a startId and a template, not both")
            }
            val selection = if (anchored) anchors(fields) else template(fields)
            return PackRequest(
                selection = selection,
                budget = PackBudget.of(fields.budget),
                minConfidence = fields.minConfidence ?: if (anchored) ANCHOR_MIN_CONFIDENCE else 0.0,
                include = include(fields.include),
                format = PackFormat.parse(fields.format),
                asOf = fields.asOf?.let(::instant),
            )
        }

        private fun template(fields: Fields): PackSelection.Template {
            val query = ContextPackQuery.of(fields.startId, fields.template, budget = PackBudget.MAX_NODES, asOf = null)
            return PackSelection.Template(query.startId, query.template)
        }

        private fun anchors(fields: Fields): PackSelection.Anchors =
            PackSelection.Anchors(
                anchors = fields.anchors.orEmpty().map { it.trim() },
                depth = fields.depth ?: PackSelection.DEFAULT_DEPTH,
                direction = fields.direction?.let(NeighbourhoodSpec::direction) ?: Direction.BOTH,
                edgeTypes = names(fields.edgeTypes),
                nodeTypes = names(fields.nodeTypes),
                includeImpact = fields.includeImpact ?: false,
            )

        private fun names(values: List<String>?): Set<String> =
            values
                .orEmpty()
                .map {
                    it.trim()
                }.filter { it.isNotEmpty() }
                .toCollection(linkedSetOf())

        private fun include(values: Map<String, Any?>?): PackInclude {
            if (values == null) return PackInclude()
            val unknown = values.keys - setOf("provenance", "properties", "retired", "stubs")
            if (unknown.isNotEmpty()) {
                throw InvalidQueryParameterException(
                    "include.${unknown.first()}",
                    "include has no field ${unknown.first()}",
                )
            }
            return PackInclude(
                provenance = flag("provenance", values["provenance"], default = true),
                properties = PropertyMode.parse(values["properties"]),
                retired = flag("retired", values["retired"], default = false),
                stubs = flag("stubs", values["stubs"], default = false),
            )
        }

        private fun flag(
            name: String,
            value: Any?,
            default: Boolean,
        ): Boolean =
            when (value) {
                null -> default
                is Boolean -> value
                else -> throw InvalidQueryParameterException("include.$name", "include.$name must be true or false, was '$value'")
            }

        private fun instant(value: String): Instant =
            try {
                Instant.parse(value.trim())
            } catch (_: DateTimeParseException) {
                throw InvalidQueryParameterException("asOf", "asOf must be an ISO-8601 instant such as 2026-09-10T00:00:00Z, was '$value'")
            }
    }
}
