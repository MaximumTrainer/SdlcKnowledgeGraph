package com.repodatagraph.eval

import com.fasterxml.jackson.databind.JsonNode

/**
 * Reduces a persisted query's GraphQL answer to what is scored (#32 FR3): the node ids it names, each
 * with the confidence the answer gave it, and the relationships it names.
 *
 * - `findNode`: the node, at its provenance's confidence.
 * - `nodeNeighbourhood`: each node at the other end of a relationship, and the relationship, in its
 *   stored direction.
 * - `blastRadius`: each affected node at its path's confidence, and every step of every path.
 * - `whoOwns`: each owning team at its path's confidence, and every step of every path.
 * - `whyDeployFailed`: the lineage (artifact, repository, pipeline, environment), the preceding
 *   successful deployment, each changed dependency's deployment, and each reason as `reason:<KIND>`,
 *   so an answer that names the right facts but gives the wrong reason loses recall.
 * - any other query: every `id` the answer holds.
 */
@Suppress("TooManyFunctions") // One per persisted query, and the readers they share.
object AnswerExtractor {
    fun extract(
        query: String,
        data: JsonNode,
    ): Answer =
        when (query) {
            FIND_NODE -> findNode(data)
            NEIGHBOURHOOD -> neighbourhood(data)
            BLAST_RADIUS -> blastRadius(data)
            WHO_OWNS -> whoOwns(data)
            WHY_DEPLOY_FAILED -> whyDeployFailed(data)
            else -> Answer(ids(data).associateWith { null })
        }

    private fun findNode(data: JsonNode): Answer {
        val node = data.path("node")
        if (!node.isObject) return Answer()
        return Answer(mapOf(node.path("id").asText() to confidence(node.path("provenance"))))
    }

    private fun neighbourhood(data: JsonNode): Answer {
        val anchor = data.path("node").path("id").textOrNull()
        val nodes = linkedMapOf<String, Double?>()
        val edges = mutableSetOf<EdgeTriple>()
        data.path("edges").forEach { edge ->
            val other = edge.path("other").path("id").textOrNull() ?: return@forEach
            nodes[other] = confidence(edge.path("provenance"))
            if (anchor != null) {
                val type = edge.path("type").asText()
                edges += if (incoming(edge.path("direction").asText())) EdgeTriple(type, other, anchor) else EdgeTriple(type, anchor, other)
            }
        }
        return Answer(nodes, edges)
    }

    private fun blastRadius(data: JsonNode): Answer {
        val affected = data.path("impact").path("affected")
        return Answer(
            nodes = affected.associate { it.path("node").path("id").asText() to it.path("confidence").doubleOrNull() },
            edges = affected.flatMap { steps(it.path("path")) }.toSet(),
        )
    }

    private fun whoOwns(data: JsonNode): Answer {
        val owners = data.path("owners").path("owners")
        return Answer(
            nodes = owners.associate { it.path("team").path("id").asText() to it.path("confidence").doubleOrNull() },
            edges = owners.flatMap { steps(it.path("via")) }.toSet(),
        )
    }

    private fun whyDeployFailed(data: JsonNode): Answer {
        val answer = data.path("whyDeploymentFailed")
        val lineage = listOf("artifact", "repository", "pipeline", "environment").mapNotNull { answer.path(it).path("id").textOrNull() }
        val preceding = listOfNotNull(answer.path("precedingSuccessfulDeployment").path("id").textOrNull())
        val changed = answer.path("changedDependencies").mapNotNull { it.path("id").textOrNull() }
        val reasons = answer.path("reasons").mapNotNull { it.path("kind").textOrNull()?.let { kind -> "$REASON$kind" } }
        return Answer((lineage + preceding + changed + reasons).associateWith { null })
    }

    private fun steps(path: JsonNode): List<EdgeTriple> =
        path.mapNotNull { step ->
            val edge = step.path("edge").textOrNull() ?: return@mapNotNull null
            EdgeTriple(edge, step.path("from").asText(), step.path("to").asText())
        }

    private fun ids(node: JsonNode): Set<String> {
        val found = sortedSetOf<String>()

        fun walk(current: JsonNode) {
            if (current.isObject) current.path("id").textOrNull()?.let(found::add)
            current.forEach(::walk)
        }
        walk(node)
        return found
    }

    private fun incoming(direction: String): Boolean = direction.lowercase() in setOf("in", "incoming", "inbound")

    private fun confidence(provenance: JsonNode): Double? = provenance.path("confidence").doubleOrNull()

    private fun JsonNode.textOrNull(): String? = if (isTextual && asText().isNotEmpty()) asText() else null

    private fun JsonNode.doubleOrNull(): Double? = if (isNumber) asDouble() else null

    const val FIND_NODE = "findNode"
    const val NEIGHBOURHOOD = "nodeNeighbourhood"
    const val BLAST_RADIUS = "blastRadius"
    const val WHO_OWNS = "whoOwns"
    const val WHY_DEPLOY_FAILED = "whyDeployFailed"
    const val REASON = "reason:"
}
