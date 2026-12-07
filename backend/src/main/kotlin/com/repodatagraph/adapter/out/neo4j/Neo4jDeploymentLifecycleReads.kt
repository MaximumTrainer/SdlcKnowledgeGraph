package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.lifecycle.RetiredReason
import com.repodatagraph.domain.model.ChangeCarried
import com.repodatagraph.domain.model.DeploymentSnapshot
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.LineageStatus
import com.repodatagraph.domain.model.LineageTraversal
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.deployedAtOf
import com.repodatagraph.domain.port.out.DeploymentLifecycleReads
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository

/**
 * Derivation's reads (#89) in Cypher, each one statement and no APOC, along the edges the registry's
 * [LineageTraversal] names, passed through [CypherBuilder] so only declared names reach a query.
 *
 * A deployment counts while it is current, or once a newer deployment of its family retired it as
 * superseded (#90): it is then the history the next one is compared with, and its relationships,
 * which the retirement closed with it, still say what it was of and where it went. Changes, work
 * items and the edges between them count only while current, as #85's lineage reads them.
 *
 * Instants are compared in Kotlin, not in Cypher: the API stores a deployment's time as the text it
 * was given and the ingest as a date-time, and Cypher does not order the two against each other.
 */
@Repository
class Neo4jDeploymentLifecycleReads(
    private val neo4jClient: Neo4jClient,
    private val cypher: CypherBuilder,
) : DeploymentLifecycleReads {
    override fun snapshots(
        deployments: Collection<NodeKey>,
        lineage: LineageTraversal,
    ): Map<NodeKey, DeploymentSnapshot> {
        val keys = deployments.filter { it.type == DEPLOYMENT }.map { it.key }.distinct()
        if (keys.isEmpty() || lineage.deployedAs.isEmpty() || lineage.placement.isEmpty()) return emptyMap()
        return neo4jClient
            .query(
                """
                UNWIND ${'$'}keys AS key
                MATCH (d:${label(DEPLOYMENT)} { key: key })
                WHERE $COUNTED
                MATCH (a:${label(ARTIFACT)})-[x:${types(lineage.deployedAs)}]->(d)
                WHERE ${heldBy("x")}
                MATCH (d)-[p:${types(lineage.placement)}]->(e:${label(ENVIRONMENT)})
                WHERE ${heldBy("p")}
                WITH d, collect(DISTINCT a) AS artifacts, collect(DISTINCT e) AS environments
                UNWIND artifacts AS a
                ${contents(lineage)}
                RETURN d { .* } AS d, [a IN artifacts | a { .key, .registry, .name }] AS artifacts,
                       [e IN environments | e { .key, .tier }] AS environments, changes
                """.trimIndent(),
            ).bindAll(mapOf("keys" to keys, "superseded" to RetiredReason.SUPERSEDED.wireName))
            .fetch()
            .all()
            .mapNotNull(::snapshot)
            .associateBy { it.key }
    }

    override fun previous(
        deployment: DeploymentSnapshot,
        lineage: LineageTraversal,
    ): DeploymentSnapshot? {
        if (deployment.family == null || lineage.contains.isEmpty()) return null
        val candidates =
            neo4jClient
                .query(
                    """
                    MATCH (e:${label(ENVIRONMENT)} { key: ${'$'}environment })<-[p:${types(lineage.placement)}]-(d:${label(DEPLOYMENT)})
                          <-[x:${types(lineage.deployedAs)}]-(a:${label(ARTIFACT)})
                    WHERE d.key <> ${'$'}self AND d.status = '${DeploymentSnapshot.SUCCESS}' AND $COUNTED
                      AND ${heldBy("p")} AND ${heldBy("x")}
                      AND coalesce(a.registry + '/', '') + a.name = ${'$'}family
                      AND EXISTS {
                        MATCH (a)-[k:${types(lineage.contains)}]->(c:${label(CHANGE)})
                        WHERE k.prov_validTo IS NULL AND c.prov_validTo IS NULL
                      }
                    RETURN DISTINCT d.key AS key, d.deployedAt AS deployedAt
                    """.trimIndent(),
                ).bindAll(
                    mapOf(
                        "environment" to deployment.environmentKey,
                        "self" to deployment.key.key,
                        "family" to deployment.family,
                        "superseded" to RetiredReason.SUPERSEDED.wireName,
                    ),
                ).fetch()
                .all()
        val before =
            candidates
                .mapNotNull { row ->
                    ProvenanceMapper.instant(row["deployedAt"])?.let { at -> NodeKey(DEPLOYMENT, row["key"].toString()) to at }
                }.filter { (key, at) -> at < deployment.deployedAt || (at == deployment.deployedAt && key.id < deployment.id) }
                .maxWithOrNull(compareBy<Pair<NodeKey, java.time.Instant>> { it.second }.thenBy { it.first.id })
                ?.first
        return before?.let { snapshots(listOf(it), lineage)[it] }
    }

    override fun historyOf(
        workItem: NodeKey,
        lineage: LineageTraversal,
    ): List<DeploymentSnapshot> {
        if (!lineage.isComplete || lineage.placement.isEmpty()) return emptyList()
        val keys =
            neo4jClient
                .query(
                    """
                    MATCH (w:${label(WORK_ITEM)} { key: ${'$'}key })<-[i:${types(lineage.implements)}]-(c:${label(CHANGE)})
                          <-[k:${types(lineage.contains)}]-(a:${label(ARTIFACT)})
                    WHERE i.prov_validTo IS NULL AND c.prov_validTo IS NULL AND k.prov_validTo IS NULL
                    WITH DISTINCT coalesce(a.registry, '') AS registry, a.name AS name
                    MATCH (f:${label(ARTIFACT)} { name: name })-[x:${types(lineage.deployedAs)}]->(d:${label(DEPLOYMENT)})
                    WHERE coalesce(f.registry, '') = registry AND $COUNTED AND ${heldBy("x")}
                    RETURN DISTINCT d.key AS key
                    """.trimIndent(),
                ).bindAll(mapOf("key" to workItem.key, "superseded" to RetiredReason.SUPERSEDED.wireName))
                .fetch()
                .all()
                .map { NodeKey(DEPLOYMENT, it["key"].toString()) }
        return snapshots(keys, lineage).values.sortedBy { it.id }
    }

    /**
     * Each change the deployment's artifacts contain, with the keys - the URIs - of the work items it
     * implements, as `changes`; empty when the artifacts contain none.
     */
    private fun contents(lineage: LineageTraversal): String {
        if (lineage.contains.isEmpty()) return "WITH d, artifacts, environments, [] AS changes"
        val implemented =
            if (lineage.implements.isEmpty()) {
                "[] AS workItems"
            } else {
                """
                [(c)-[i:${types(lineage.implements)}]->(w:${label(WORK_ITEM)})
                  WHERE i.prov_validTo IS NULL AND w.prov_validTo IS NULL | w.key] AS workItems
                """.trimIndent()
            }
        return """
            OPTIONAL MATCH (a)-[k:${types(lineage.contains)}]->(c:${label(CHANGE)})
            WHERE k.prov_validTo IS NULL AND c.prov_validTo IS NULL
            WITH d, artifacts, environments, c
            WITH d, artifacts, environments, c, $implemented
            WITH d, artifacts, environments,
                 collect(CASE WHEN c IS NULL THEN null ELSE { id: c.id, sha: c.sha, workItems: workItems } END) AS changes
            """.trimIndent()
    }

    @Suppress("UNCHECKED_CAST")
    private fun snapshot(row: Map<String, Any?>): DeploymentSnapshot? {
        val node = GraphRowMapper.toNode(DEPLOYMENT, row["d"])
        val deployedAt = deployedAtOf(node)
        val artifacts = (row["artifacts"] as? List<Map<String, Any?>>).orEmpty().sortedBy { it["key"].toString() }
        val environment =
            (row["environments"] as? List<Map<String, Any?>>)
                .orEmpty()
                .minWithOrNull(compareBy<Map<String, Any?>> { EnvironmentTier.of(it["tier"]).ordinal }.thenBy { it["key"].toString() })
        if (deployedAt == null || environment == null) return null
        val changes =
            (row["changes"] as? List<Map<String, Any?>>)
                .orEmpty()
                .map { change ->
                    ChangeCarried(
                        id = change["id"].toString(),
                        sha = change["sha"]?.toString().orEmpty(),
                        workItems = (change["workItems"] as? List<*>).orEmpty().map { it.toString() }.toSet(),
                    )
                }.distinctBy { it.id }
                .sortedBy { it.id }
        return DeploymentSnapshot(
            id = node.id,
            status = node.props["status"]?.toString().orEmpty(),
            deployedAt = deployedAt,
            environmentKey = environment["key"].toString(),
            environmentTier = EnvironmentTier.of(environment["tier"]),
            family = artifacts.firstOrNull()?.let { family(it) },
            lineage = if (changes.isEmpty()) LineageStatus.UNKNOWN else LineageStatus.KNOWN,
            changes = changes,
            provenance = node.provenance,
        )
    }

    /** `ghcr.io/acme/payments`: the artifact's registry and name, or its name alone without a registry. */
    private fun family(artifact: Map<String, Any?>): String {
        val registry = artifact["registry"]?.toString()
        val name = artifact["name"].toString()
        return if (registry.isNullOrEmpty()) name else "$registry/$name"
    }

    private fun label(type: String): String = cypher.nodeLabel(type)

    private fun types(edges: Set<String>): String = edges.joinToString("|") { cypher.edgeType(it) }

    /** A deployment's relationship, current or closed by the retirement that superseded it. */
    private fun heldBy(relationship: String): String = "($relationship.prov_validTo IS NULL OR d.prov_validTo IS NOT NULL)"

    private companion object {
        const val ARTIFACT = "Artifact"
        const val DEPLOYMENT = "Deployment"
        const val ENVIRONMENT = "Environment"
        const val CHANGE = "Change"
        const val WORK_ITEM = "ExternalWorkItem"

        /** A deployment derivation counts: current, or retired only because a newer one superseded it. */
        const val COUNTED = "(d.prov_validTo IS NULL OR d.prov_retiredReason = \$superseded)"
    }
}
