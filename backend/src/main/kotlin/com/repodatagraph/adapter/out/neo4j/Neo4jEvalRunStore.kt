package com.repodatagraph.adapter.out.neo4j

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.model.EvalRun
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.EvalRunStore
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * Published evaluation runs in Neo4j (#32 FR8): one node of the ontology's EvalRun meta type each,
 * keyed by id, with no relationships. The scores are JSON on the node, since a node's properties are
 * scalars, and so is the whole report. Never versioned and not logged on the change feed: a run is
 * the harness's record of a build, not a fact about the delivery graph.
 */
@Repository
class Neo4jEvalRunStore(
    private val neo4jClient: Neo4jClient,
    private val objectMapper: ObjectMapper,
) : EvalRunStore {
    override fun save(run: EvalRun) {
        val props =
            mapOf(
                "runAt" to ProvenanceMapper.storable(run.runAt),
                "gitSha" to run.gitSha,
                "ontologyVersion" to run.ontologyVersion,
                "policyRevision" to run.policyRevision,
                "passed" to run.passed,
                "overall" to objectMapper.writeValueAsString(run.overall),
                "byType" to objectMapper.writeValueAsString(run.byType),
                "report" to run.report,
            )
        neo4jClient
            .query("CREATE (r:$LABEL { key: ${'$'}key }) SET r += ${'$'}props, r.id = '$LABEL:' + ${'$'}key")
            .bindAll(mapOf("key" to run.id, "props" to props + ProvenanceMapper.toProperties(provenance(run))))
            .run()
    }

    override fun latest(): EvalRun? = recent(1).firstOrNull()

    override fun recent(limit: Int): List<EvalRun> =
        neo4jClient
            .query("MATCH (r:$LABEL) RETURN r { .* } AS r ORDER BY r.runAt DESC, r.key LIMIT ${'$'}limit")
            .bindAll(mapOf("limit" to limit.toLong()))
            .fetch()
            .all()
            .map { run(it["r"]) }

    private fun provenance(run: EvalRun): Provenance =
        Provenance(sourceSystem = SOURCE, sourceId = run.id, ingestedAt = run.runAt, validFrom = run.runAt)

    @Suppress("UNCHECKED_CAST")
    private fun run(value: Any?): EvalRun {
        val r = value as Map<String, Any?>
        return EvalRun(
            id = r["key"].toString(),
            runAt = ProvenanceMapper.instant(r["runAt"]) ?: Instant.EPOCH,
            gitSha = r["gitSha"]?.toString().orEmpty(),
            ontologyVersion = r["ontologyVersion"]?.toString().orEmpty(),
            policyRevision = r["policyRevision"]?.toString().orEmpty(),
            passed = r["passed"] == true,
            overall = objectMapper.readValue(r["overall"]?.toString() ?: "{}", SCORES),
            byType = objectMapper.readValue(r["byType"]?.toString() ?: "{}", BY_TYPE),
            report = r["report"]?.toString() ?: "{}",
        )
    }

    private companion object {
        const val LABEL = EvalRun.NODE_TYPE

        /** The graph's record of itself (sources.yaml). */
        const val SOURCE = "sdlc-knowledge-graph"
        val SCORES = object : TypeReference<Map<String, Double>>() {}
        val BY_TYPE = object : TypeReference<Map<String, Map<String, Double>>>() {}
    }
}
