package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.out.NodeSearch
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository

/**
 * Searches the graph by part of a node's key or name (#97 FR-2): one Cypher query over the labels of
 * the types asked for, case-insensitive, ranked exact, then prefix, then anywhere, shorter keys first.
 * A scan rather than an index: the graph is small enough that a full-text index is not yet worth its
 * upkeep, and the limit bounds what comes back.
 */
@Repository
class Neo4jNodeSearch(
    private val neo4jClient: Neo4jClient,
    private val cypher: CypherBuilder,
    private val registry: OntologyRegistry,
) : NodeSearch {
    override fun search(
        text: String,
        type: String?,
        limit: Int,
    ): List<GraphNode> {
        val needle = text.lowercase()
        if (needle.isEmpty() || limit < 1) return emptyList()
        val labels =
            if (type !=
                null
            ) {
                listOf(cypher.nodeLabel(type))
            } else {
                registry.allNodeTypes().filterNot { it.meta }.map { cypher.nodeLabel(it.name) }
            }
        return neo4jClient
            .query(
                """
                MATCH (n)
                WHERE any(label IN labels(n) WHERE label IN ${'$'}labels)
                  AND (toLower(n.key) CONTAINS ${'$'}q OR toLower(coalesce(toString(n.name), '')) CONTAINS ${'$'}q)
                WITH n, toLower(n.key) AS key, toLower(coalesce(toString(n.name), '')) AS name
                RETURN [label IN labels(n) WHERE label IN ${'$'}labels][0] AS type, n { .* } AS n
                ORDER BY CASE
                    WHEN key = ${'$'}q OR name = ${'$'}q THEN 0
                    WHEN key STARTS WITH ${'$'}q OR name STARTS WITH ${'$'}q THEN 1
                    ELSE 2
                  END, size(key), key
                LIMIT ${'$'}limit
                """.trimIndent(),
            ).bindAll(mapOf("labels" to labels, "q" to needle, "limit" to limit.toLong()))
            .fetch()
            .all()
            .map { GraphRowMapper.toNode(it["type"] as String, it["n"]) }
    }
}
