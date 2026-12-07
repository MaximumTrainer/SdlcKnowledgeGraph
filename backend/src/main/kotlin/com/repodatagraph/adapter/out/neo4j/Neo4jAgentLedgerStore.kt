package com.repodatagraph.adapter.out.neo4j

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.Consulted
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionCitation
import com.repodatagraph.domain.model.DecisionEdge
import com.repodatagraph.domain.model.DecisionKind
import com.repodatagraph.domain.model.LedgerEntry
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Outcome
import com.repodatagraph.domain.model.OutcomeKind
import com.repodatagraph.domain.model.OutcomeLink
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.RiskAssessment
import com.repodatagraph.domain.model.RunCursor
import com.repodatagraph.domain.model.RunFilter
import com.repodatagraph.domain.model.RunStatus
import com.repodatagraph.domain.port.out.AgentLedgerStore
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * The agent decision ledger in Neo4j (#78, ADR-0026): runs and decisions as nodes of the ontology's
 * AgentRun and Decision meta types, keyed by id.
 *
 * A run HAS_DECISION each decision made in it; a decision is ACTED_ON its target and CITES each fact
 * it relied on, the edge stamped with what the graph said of the fact then. What a run consulted is
 * JSON on the run, bounded, since it is a list of pairs and a node's properties are scalars; so are a
 * decision's risk assessment and cited relationships. An outcome is an OUTCOME_OF edge from the node
 * that named the decision. Ledger writes are not logged on the change feed (ADR-0026).
 */
@Repository
@Suppress("TooManyFunctions") // One per AgentLedgerStore operation, and the mapping each needs.
class Neo4jAgentLedgerStore(
    private val neo4jClient: Neo4jClient,
    private val cypher: CypherBuilder,
    private val objectMapper: ObjectMapper,
) : AgentLedgerStore {
    override fun createRun(run: AgentRun) {
        neo4jClient
            .query("CREATE (r:$RUN { key: ${'$'}key }) SET r += ${'$'}props, r.id = '$RUN:' + ${'$'}key")
            .bindAll(mapOf("key" to run.id, "props" to properties(run) + ProvenanceMapper.toProperties(provenance(run))))
            .run()
    }

    override fun findRun(id: String): AgentRun? =
        neo4jClient
            .query("MATCH (r:$RUN { key: ${'$'}key }) RETURN r { .* } AS r")
            .bindAll(mapOf("key" to id))
            .fetch()
            .one()
            .map { run(it["r"]) }
            .orElse(null)

    override fun finishRun(
        id: String,
        status: RunStatus,
        at: Instant,
    ): Boolean =
        count(
            """
            MATCH (r:$RUN { key: ${'$'}key }) WHERE r.status = '${RunStatus.RUNNING.wireName}'
            SET r.status = ${'$'}status, r.finishedAt = ${'$'}at
            RETURN count(r) AS n
            """.trimIndent(),
            mapOf("key" to id, "status" to status.wireName, "at" to ProvenanceMapper.storable(at)),
        ) > 0

    override fun recordConsulted(
        id: String,
        expectedQueryCount: Int,
        consulted: List<Consulted>,
    ): Boolean =
        count(
            """
            MATCH (r:$RUN { key: ${'$'}key })
            WHERE r.status = '${RunStatus.RUNNING.wireName}' AND coalesce(r.queryCount, 0) = ${'$'}expected
            SET r.queryCount = ${'$'}expected + 1, r.consulted = ${'$'}consulted
            RETURN count(r) AS n
            """.trimIndent(),
            mapOf(
                "key" to id,
                "expected" to expectedQueryCount.toLong(),
                "consulted" to objectMapper.writeValueAsString(consulted.map { mapOf("nodeId" to it.nodeId, "query" to it.query) }),
            ),
        ) > 0

    override fun createDecision(decision: Decision) {
        val target = NodeKey.parse(decision.target)
        val groups =
            decision.cites
                .groupBy { NodeKey.parse(it.nodeId).type }
                .entries
                .toList()
        // One subquery per cited type: a label is not a parameter, and each is one the ontology declares.
        val citing =
            groups.indices.joinToString("\n") { index ->
                """
                CALL {
                  WITH d
                  UNWIND ${'$'}cites$index AS c
                  MATCH (n:${cypher.nodeLabel(groups[index].key)} { key: c.key })
                  CREATE (d)-[e:$CITES]->(n)
                  SET e += c.props
                }
                """.trimIndent()
            }
        neo4jClient
            .query(
                """
                MATCH (r:$RUN { key: ${'$'}run })
                CREATE (d:$DECISION { key: ${'$'}key })
                SET d += ${'$'}props, d.id = '$DECISION:' + ${'$'}key, r.decisionCount = coalesce(r.decisionCount, 0) + 1
                CREATE (r)-[:$HAS_DECISION]->(d)
                WITH d
                CALL {
                  WITH d
                  MATCH (t:${cypher.nodeLabel(target.type)} { key: ${'$'}target })
                  CREATE (d)-[:$ACTED_ON]->(t)
                }
                $citing
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "run" to decision.runId,
                    "key" to decision.id,
                    "target" to target.key,
                    "props" to properties(decision) + ProvenanceMapper.toProperties(provenance(decision)),
                ) + citeParameters(groups),
            ).run()
    }

    /** Each cited type's citations, as the subquery for that type unwinds them. */
    private fun citeParameters(groups: List<Map.Entry<String, List<DecisionCitation>>>): Map<String, Any?> =
        groups
            .mapIndexed { index, group ->
                "cites$index" to
                    group.value.map { cite ->
                        mapOf(
                            "key" to NodeKey.parse(cite.nodeId).key,
                            "props" to
                                mapOf(
                                    "query" to cite.query,
                                    "confidenceSeen" to cite.confidenceSeen,
                                    "observedAtSeen" to ProvenanceMapper.storable(cite.observedAtSeen),
                                    "validToSeen" to ProvenanceMapper.storable(cite.validToSeen),
                                ),
                        )
                    }
            }.toMap()

    override fun decisionsOf(runId: String): List<Decision> =
        neo4jClient
            .query(
                """
                MATCH (:$RUN { key: ${'$'}run })-[:$HAS_DECISION]->(d:$DECISION)
                $DETAIL
                RETURN d { .* } AS d, cites, outcomes
                ORDER BY d.decidedAt, d.key
                """.trimIndent(),
            ).bindAll(mapOf("run" to runId))
            .fetch()
            .all()
            .map { decision(it) }

    override fun runs(
        filter: RunFilter,
        after: RunCursor?,
        limit: Int,
    ): List<AgentRun> =
        neo4jClient
            .query(
                """
                MATCH (r:$RUN)
                WHERE (${'$'}agent IS NULL OR r.agentId = ${'$'}agent)
                  AND (${'$'}status IS NULL OR r.status = ${'$'}status)
                  AND (${'$'}since IS NULL OR r.startedAt >= ${'$'}since)
                  AND (${'$'}afterAt IS NULL OR r.startedAt < ${'$'}afterAt
                       OR (r.startedAt = ${'$'}afterAt AND r.key < ${'$'}afterId))
                WITH r ORDER BY r.startedAt DESC, r.key DESC LIMIT ${'$'}limit
                RETURN r { .* } AS r
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "agent" to filter.agentId,
                    "status" to filter.status?.wireName,
                    "since" to ProvenanceMapper.storable(filter.since),
                    "afterAt" to ProvenanceMapper.storable(after?.startedAt),
                    "afterId" to after?.id,
                    "limit" to limit.toLong(),
                ),
            ).fetch()
            .all()
            .map { run(it["r"]) }

    override fun activity(
        nodeId: String,
        depth: Int,
        since: Instant?,
        limit: Int,
    ): List<LedgerEntry> {
        val node = NodeKey.parse(nodeId)
        val label = cypher.nodeLabel(node.type)
        val near =
            if (depth > 0) {
                """
                UNION
                WITH n
                MATCH (d:$DECISION)-[:$ACTED_ON|$CITES]->(m)--(n)
                WHERE NOT m:$DECISION AND NOT m:$RUN
                RETURN d
                """.trimIndent()
            } else {
                ""
            }
        return entries(
            """
            MATCH (n:$label { key: ${'$'}key })
            CALL {
              WITH n
              MATCH (d:$DECISION)-[:$ACTED_ON|$CITES]->(n)
              RETURN d
              UNION
              WITH n
              MATCH (n)-[:$OUTCOME_OF]->(d:$DECISION)
              RETURN d
              $near
            }
            WITH DISTINCT d
            WHERE ${'$'}since IS NULL OR d.decidedAt >= ${'$'}since
            WITH d ORDER BY d.decidedAt DESC, d.key DESC LIMIT ${'$'}limit
            """.trimIndent(),
            mapOf("key" to node.key, "since" to ProvenanceMapper.storable(since), "limit" to limit.toLong()),
        )
    }

    override fun precedingDecisions(
        targets: Set<String>,
        outcomeOf: String,
        after: Instant?,
        before: Instant,
    ): List<LedgerEntry> {
        val deployment = NodeKey.parse(outcomeOf)
        val byType =
            targets
                .map(NodeKey::parse)
                .groupBy { it.type }
                .entries
                .toList()
        val acted =
            byType.indices.joinToString("\n") { index ->
                """
                UNION
                MATCH (d:$DECISION)-[:$ACTED_ON]->(t:${cypher.nodeLabel(byType[index].key)})
                WHERE t.key IN ${'$'}targets$index
                  AND (${'$'}after IS NULL OR d.decidedAt > ${'$'}after) AND d.decidedAt <= ${'$'}before
                RETURN d
                """.trimIndent()
            }
        return entries(
            """
            CALL {
              MATCH (:${cypher.nodeLabel(deployment.type)} { key: ${'$'}deployment })-[:$OUTCOME_OF]->(d:$DECISION)
              RETURN d
              $acted
            }
            WITH DISTINCT d ORDER BY d.decidedAt DESC, d.key DESC LIMIT $MAX_PRECEDING
            """.trimIndent(),
            mapOf(
                "deployment" to deployment.key,
                "after" to ProvenanceMapper.storable(after),
                "before" to ProvenanceMapper.storable(before),
            ) + byType.mapIndexed { index, group -> "targets$index" to group.value.map { it.key } }.toMap(),
        )
    }

    override fun linkOutcome(
        decisionRef: String,
        nodeId: String,
        kind: OutcomeKind,
        observedAt: Instant,
    ): OutcomeLink {
        val node = NodeKey.parse(nodeId)
        val row =
            neo4jClient
                .query(
                    """
                    OPTIONAL MATCH (d:$DECISION { decisionRef: ${'$'}ref })
                    OPTIONAL MATCH (n:${cypher.nodeLabel(node.type)} { key: ${'$'}key })
                    CALL {
                      WITH d, n
                      WITH d, n WHERE d IS NOT NULL AND n IS NOT NULL
                      MERGE (n)-[o:$OUTCOME_OF]->(d)
                      WITH o, o.outcomeKind AS before
                      SET o.outcomeKind = ${'$'}kind,
                          o.observedAt = CASE WHEN before = ${'$'}kind THEN o.observedAt ELSE ${'$'}at END
                      RETURN before
                    }
                    RETURN before
                    """.trimIndent(),
                ).bindAll(
                    mapOf(
                        "ref" to decisionRef,
                        "key" to node.key,
                        "kind" to kind.wireName,
                        "at" to ProvenanceMapper.storable(observedAt),
                    ),
                ).fetch()
                .first()
        return when {
            row.isEmpty -> OutcomeLink.UNMATCHED
            row.get()["before"] == kind.wireName -> OutcomeLink.UNCHANGED
            else -> OutcomeLink.LINKED
        }
    }

    override fun abandonStartedBefore(
        cutoff: Instant,
        at: Instant,
    ): List<AgentRun> =
        neo4jClient
            .query(
                """
                MATCH (r:$RUN { status: '${RunStatus.RUNNING.wireName}' })
                WHERE datetime(r.startedAt) < ${'$'}cutoff
                SET r.status = '${RunStatus.ABANDONED.wireName}', r.finishedAt = ${'$'}at
                RETURN r { .* } AS r
                """.trimIndent(),
            ).bindAll(mapOf("cutoff" to ProvenanceMapper.storable(cutoff), "at" to ProvenanceMapper.storable(at)))
            .fetch()
            .all()
            .map { run(it["r"]) }

    /** The decisions [match] leaves in `d`, each with its run, citations and outcomes. */
    private fun entries(
        match: String,
        parameters: Map<String, Any?>,
    ): List<LedgerEntry> =
        neo4jClient
            .query(
                """
                $match
                MATCH (r:$RUN)-[:$HAS_DECISION]->(d)
                $DETAIL
                RETURN d { .* } AS d, r { .* } AS r, cites, outcomes
                ORDER BY d.decidedAt DESC, d.key DESC
                """.trimIndent(),
            ).bindAll(parameters)
            .fetch()
            .all()
            .map { LedgerEntry(decision(it), run(it["r"])) }

    private fun count(
        query: String,
        parameters: Map<String, Any?>,
    ): Long =
        neo4jClient
            .query(query)
            .bindAll(parameters)
            .fetchAs(Long::class.javaObjectType)
            .one()
            .orElse(0L)

    private fun properties(run: AgentRun): Map<String, Any?> =
        mapOf(
            "agentId" to run.agentId,
            "agentKind" to run.agentKind,
            "actorId" to run.actorId,
            "onBehalfOf" to run.onBehalfOf,
            "goal" to run.goal,
            "host" to run.host,
            "externalRef" to run.externalRef,
            "status" to run.status.wireName,
            "startedAt" to ProvenanceMapper.storable(run.startedAt),
            "finishedAt" to ProvenanceMapper.storable(run.finishedAt),
            "queryCount" to run.queryCount.toLong(),
            "decisionCount" to run.decisionCount.toLong(),
            "consulted" to "[]",
        )

    private fun properties(decision: Decision): Map<String, Any?> =
        mapOf(
            "runId" to decision.runId,
            "agentId" to decision.agentId,
            "kind" to decision.kind.wireName,
            "action" to decision.action,
            "target" to decision.target,
            "rationale" to decision.rationale,
            "riskAssessment" to decision.riskAssessment?.let(objectMapper::writeValueAsString),
            "citedEdges" to objectMapper.writeValueAsString(decision.citedEdges),
            "decidedAt" to ProvenanceMapper.storable(decision.decidedAt),
            "decisionRef" to decision.decisionRef,
        )

    /** A run is its starter's own record of itself, as sure as anything it writes. */
    private fun provenance(run: AgentRun): Provenance =
        Provenance(
            sourceSystem = "${run.agentKind}:${run.agentId}",
            sourceId = run.id,
            ingestedAt = run.startedAt,
            validFrom = run.startedAt,
            writtenBy = run.agentId,
            principalType = run.agentKind,
        )

    private fun provenance(decision: Decision): Provenance =
        Provenance(
            sourceSystem = "agent-run:${decision.runId}",
            sourceId = decision.id,
            ingestedAt = decision.decidedAt,
            validFrom = decision.decidedAt,
            writtenBy = decision.agentId,
        )

    @Suppress("UNCHECKED_CAST")
    private fun run(value: Any?): AgentRun {
        val r = value as Map<String, Any?>
        return AgentRun(
            id = r["key"].toString(),
            agentId = r["agentId"].toString(),
            agentKind = r["agentKind"].toString(),
            actorId = r["actorId"]?.toString(),
            onBehalfOf = r["onBehalfOf"]?.toString(),
            goal = r["goal"]?.toString().orEmpty(),
            host = r["host"]?.toString().orEmpty(),
            externalRef = r["externalRef"]?.toString(),
            status = RunStatus.fromWireName(r["status"]?.toString()) ?: RunStatus.RUNNING,
            startedAt = ProvenanceMapper.instant(r["startedAt"]) ?: Instant.EPOCH,
            finishedAt = ProvenanceMapper.instant(r["finishedAt"]),
            queryCount = (r["queryCount"] as? Number)?.toInt() ?: 0,
            decisionCount = (r["decisionCount"] as? Number)?.toInt() ?: 0,
            consulted =
                r["consulted"]
                    ?.toString()
                    ?.let { json ->
                        objectMapper.readValue(json, MAPS).map { Consulted(it["nodeId"].toString(), it["query"]?.toString()) }
                    }.orEmpty(),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun decision(row: Map<String, Any?>): Decision {
        val d = row["d"] as Map<String, Any?>
        val cites = (row["cites"] as? List<Map<String, Any?>>).orEmpty()
        val outcomes = (row["outcomes"] as? List<Map<String, Any?>>).orEmpty()
        return Decision(
            id = d["key"].toString(),
            runId = d["runId"].toString(),
            agentId = d["agentId"].toString(),
            kind = DecisionKind.fromWireName(d["kind"]?.toString()) ?: DecisionKind.ACT,
            action = d["action"]?.toString().orEmpty(),
            target = d["target"]?.toString().orEmpty(),
            rationale = d["rationale"]?.toString().orEmpty(),
            riskAssessment = d["riskAssessment"]?.toString()?.let { objectMapper.readValue(it, RiskAssessment::class.java) },
            decidedAt = ProvenanceMapper.instant(d["decidedAt"]) ?: Instant.EPOCH,
            decisionRef = d["decisionRef"].toString(),
            cites =
                cites.map {
                    DecisionCitation(
                        nodeId = it["nodeId"].toString(),
                        query = it["query"]?.toString(),
                        confidenceSeen = (it["confidenceSeen"] as? Number)?.toDouble(),
                        observedAtSeen = ProvenanceMapper.instant(it["observedAtSeen"]),
                        validToSeen = ProvenanceMapper.instant(it["validToSeen"]),
                    )
                },
            citedEdges = d["citedEdges"]?.toString()?.let { objectMapper.readValue(it, EDGES) }.orEmpty(),
            outcomes =
                outcomes.mapNotNull { outcome ->
                    OutcomeKind.fromWireName(outcome["outcomeKind"]?.toString())?.let {
                        Outcome(outcome["nodeId"].toString(), it, ProvenanceMapper.instant(outcome["observedAt"]) ?: Instant.EPOCH)
                    }
                },
        )
    }

    private companion object {
        const val RUN = "AgentRun"
        const val DECISION = "Decision"
        const val HAS_DECISION = "HAS_DECISION"
        const val ACTED_ON = "ACTED_ON"
        const val CITES = "CITES"
        const val OUTCOME_OF = "OUTCOME_OF"
        const val MAX_PRECEDING = 50
        val MAPS = object : TypeReference<List<Map<String, Any?>>>() {}
        val EDGES = object : TypeReference<List<DecisionEdge>>() {}

        /** A decision's citations and outcomes, in the order they were made and observed. */
        val DETAIL =
            """
            CALL {
              WITH d
              OPTIONAL MATCH (d)-[c:$CITES]->(n)
              WITH c, n ORDER BY n.id
              RETURN collect(CASE WHEN n IS NULL THEN null ELSE {
                nodeId: n.id, query: c.query, confidenceSeen: c.confidenceSeen,
                observedAtSeen: c.observedAtSeen, validToSeen: c.validToSeen } END) AS cites
            }
            CALL {
              WITH d
              OPTIONAL MATCH (o)-[x:$OUTCOME_OF]->(d)
              WITH o, x ORDER BY x.observedAt
              RETURN collect(CASE WHEN o IS NULL THEN null ELSE {
                nodeId: o.id, outcomeKind: x.outcomeKind, observedAt: x.observedAt } END) AS outcomes
            }
            """.trimIndent()
    }
}
