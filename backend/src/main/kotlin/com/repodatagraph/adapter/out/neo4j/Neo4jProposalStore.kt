package com.repodatagraph.adapter.out.neo4j

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalCounts
import com.repodatagraph.domain.model.ProposalCursor
import com.repodatagraph.domain.model.ProposalFilter
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalOp
import com.repodatagraph.domain.model.ProposalPayload
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.ProposalStore
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * Proposals in Neo4j (#74, ADR-0025), as nodes of the ontology's Proposal meta type keyed by id.
 *
 * The proposed fact is held as JSON in `payload`, since its properties are any the ontology declares
 * for its type and a node's properties are scalars; its type and target key are properties of their
 * own, so the queue is filtered and looked up without reading it. Its provenance is its proposer's
 * inference at the confidence given. A proposal that supersedes a rejection marks the rejection
 * superseded and points SUPERSEDES at it in the statement that creates it; a decision is made only
 * while the proposal is pending, and is logged on the change feed in the statement that makes it.
 * Creating a proposal logs nothing: the feed's vocabulary has no event for it (ADR-0023).
 */
@Repository
@Suppress("TooManyFunctions") // One per ProposalStore operation, and the mapping each needs.
class Neo4jProposalStore(
    private val neo4jClient: Neo4jClient,
    private val attribution: ChangeAttribution,
    private val objectMapper: ObjectMapper,
) : ProposalStore {
    override fun create(proposal: Proposal) {
        val provenance = ProvenanceMapper.toProperties(provenanceOf(proposal))
        neo4jClient
            .query(
                """
                CREATE (p:$LABEL { key: ${'$'}key })
                SET p += ${'$'}props, p.id = '$LABEL:' + ${'$'}key
                WITH p
                OPTIONAL MATCH (old:$LABEL { key: ${'$'}supersedes })
                FOREACH (o IN CASE WHEN old IS NULL THEN [] ELSE [old] END |
                  SET o.status = '${ProposalStatus.SUPERSEDED.wireName}'
                  CREATE (p)-[r:$SUPERSEDES]->(o)
                  SET r += ${'$'}provenance
                )
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "key" to proposal.id,
                    "props" to properties(proposal) + provenance,
                    "supersedes" to proposal.supersedes,
                    "provenance" to provenance,
                ),
            ).run()
    }

    override fun find(id: String): Proposal? = one("MATCH (p:$LABEL { key: ${'$'}key })", mapOf("key" to id))

    override fun pendingFor(targetKey: String): Proposal? =
        one(
            "MATCH (p:$LABEL { targetKey: ${'$'}target, status: '${ProposalStatus.PENDING.wireName}' })",
            mapOf("target" to targetKey),
            "ORDER BY p.createdAt",
        )

    override fun lastRejectedFor(targetKey: String): Proposal? =
        one(
            "MATCH (p:$LABEL { targetKey: ${'$'}target, status: '${ProposalStatus.REJECTED.wireName}' })",
            mapOf("target" to targetKey),
            "ORDER BY p.decidedAt DESC",
        )

    override fun page(
        filter: ProposalFilter,
        after: ProposalCursor?,
        limit: Int,
    ): List<Proposal> =
        neo4jClient
            .query(
                """
                MATCH (p:$LABEL)
                WHERE (${'$'}status IS NULL OR p.status = ${'$'}status)
                  AND (${'$'}type IS NULL OR p.type = ${'$'}type)
                  AND (${'$'}proposedBy IS NULL OR p.proposedBy = ${'$'}proposedBy
                       OR p.proposedByKind + ':' + p.proposedBy = ${'$'}proposedBy)
                  AND (${'$'}afterAt IS NULL OR p.createdAt > ${'$'}afterAt
                       OR (p.createdAt = ${'$'}afterAt AND p.key > ${'$'}afterId))
                WITH p ORDER BY p.createdAt, p.key LIMIT ${'$'}limit
                RETURN p { .* } AS p
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "status" to filter.status?.wireName,
                    "type" to filter.type,
                    "proposedBy" to filter.proposedBy,
                    "afterAt" to ProvenanceMapper.storable(after?.createdAt),
                    "afterId" to after?.id,
                    "limit" to limit.toLong(),
                ),
            ).fetch()
            .all()
            .map { proposal(it) }

    override fun decide(proposal: Proposal): Boolean {
        val op = if (proposal.status == ProposalStatus.REJECTED) ChangeOp.PROPOSAL_REJECTED else ChangeOp.PROPOSAL_ACCEPTED
        val changed = listOfNotNull("status", "decidedAt", "decidedBy", proposal.reason?.let { "reason" })
        val sourceSystem = if (proposal.decidedBy == AUTO) proposal.sourceSystem else Provenance.MANUAL
        return neo4jClient
            .query(
                """
                MATCH (p:$LABEL { key: ${'$'}key })
                WHERE p.status = '${ProposalStatus.PENDING.wireName}'
                SET p += ${'$'}decision
                WITH p
                ${ChangeLogCypher.emit("p", "[${ChangeLogCypher.nodeChange("${'$'}op", "'$LABEL'", "p.key", "${'$'}changed")}]")}
                RETURN count(p) AS decided
                """.trimIndent(),
            ).bindAll(
                mapOf(
                    "key" to proposal.id,
                    "decision" to
                        mapOf(
                            "status" to proposal.status.wireName,
                            "decidedAt" to ProvenanceMapper.storable(proposal.decidedAt),
                            "decidedBy" to proposal.decidedBy,
                            "reason" to proposal.reason,
                        ),
                    "op" to op.wireName,
                    "changed" to changed,
                ) + attribution.current(sourceSystem),
            ).fetchAs(Long::class.javaObjectType)
            .one()
            .orElse(0L) > 0L
    }

    override fun counts(staleBefore: Instant): ProposalCounts =
        neo4jClient
            .query(
                """
                MATCH (p:$LABEL { status: '${ProposalStatus.PENDING.wireName}' })
                RETURN count(p) AS pending, count(CASE WHEN p.createdAt < ${'$'}before THEN 1 END) AS stale
                """.trimIndent(),
            ).bindAll(mapOf("before" to ProvenanceMapper.storable(staleBefore)))
            .fetch()
            .one()
            .map { ProposalCounts(long(it["pending"]), long(it["stale"])) }
            .orElse(ProposalCounts(0, 0))

    private fun one(
        match: String,
        parameters: Map<String, Any?>,
        order: String = "",
    ): Proposal? =
        neo4jClient
            .query("$match WITH p $order LIMIT 1 RETURN p { .* } AS p")
            .bindAll(parameters)
            .fetch()
            .one()
            .map { proposal(it) }
            .orElse(null)

    private fun properties(proposal: Proposal): Map<String, Any?> =
        mapOf(
            "kind" to proposal.kind.wireName,
            "type" to proposal.payload.type,
            "payload" to objectMapper.writeValueAsString(payloadJson(proposal.payload)),
            "status" to proposal.status.wireName,
            "targetKey" to proposal.targetKey,
            "proposedBy" to proposal.proposedBy,
            "proposedByKind" to proposal.proposedByKind,
            "confidence" to proposal.confidence,
            "rationale" to proposal.rationale,
            "evidence" to proposal.evidence,
            "warnings" to proposal.warnings,
            "createdAt" to ProvenanceMapper.storable(proposal.createdAt),
            "decidedAt" to ProvenanceMapper.storable(proposal.decidedAt),
            "decidedBy" to proposal.decidedBy,
            "reason" to proposal.reason,
            "supersedes" to proposal.supersedes,
            "decisionRef" to proposal.decisionRef,
        )

    private fun payloadJson(payload: ProposalPayload): Map<String, Any?> =
        mapOf(
            "type" to payload.type,
            "props" to payload.props,
            "fromId" to payload.fromId,
            "toId" to payload.toId,
            "op" to payload.op.wireName,
        )

    @Suppress("UNCHECKED_CAST")
    private fun proposal(row: Map<String, Any?>): Proposal {
        val p = row["p"] as Map<String, Any?>
        val payload = objectMapper.readValue(p["payload"].toString(), PAYLOAD)
        return Proposal(
            id = p["key"].toString(),
            kind = ProposalKind.fromWireName(p["kind"]?.toString()) ?: ProposalKind.NODE,
            payload =
                ProposalPayload(
                    type = payload["type"].toString(),
                    props = (payload["props"] as? Map<String, Any?>).orEmpty(),
                    fromId = payload["fromId"]?.toString(),
                    toId = payload["toId"]?.toString(),
                    op = ProposalOp.fromWireName(payload["op"]?.toString()) ?: ProposalOp.CREATE,
                ),
            status = ProposalStatus.fromWireName(p["status"]?.toString()) ?: ProposalStatus.PENDING,
            targetKey = p["targetKey"].toString(),
            proposedBy = p["proposedBy"].toString(),
            proposedByKind = p["proposedByKind"].toString(),
            confidence = (p["confidence"] as? Number)?.toDouble() ?: 0.0,
            rationale = p["rationale"]?.toString(),
            evidence = strings(p["evidence"]),
            createdAt = ProvenanceMapper.instant(p["createdAt"]) ?: Instant.EPOCH,
            decidedAt = ProvenanceMapper.instant(p["decidedAt"]),
            decidedBy = p["decidedBy"]?.toString(),
            reason = p["reason"]?.toString(),
            supersedes = p["supersedes"]?.toString(),
            warnings = strings(p["warnings"]),
            decisionRef = p["decisionRef"]?.toString(),
        )
    }

    /** The proposer's inference, at the confidence it gave, sourced to the proposal itself. */
    private fun provenanceOf(proposal: Proposal): Provenance =
        Provenance(
            sourceSystem = proposal.sourceSystem,
            sourceId = proposal.id,
            ingestedAt = proposal.createdAt,
            validFrom = proposal.createdAt,
            confidence = proposal.confidence,
            inferred = true,
            writtenBy = proposal.proposedBy,
            principalType = proposal.proposedByKind,
        )

    private fun strings(value: Any?): List<String> = (value as? List<*>).orEmpty().map { it.toString() }

    private fun long(value: Any?): Long = (value as? Number)?.toLong() ?: 0L

    private companion object {
        const val LABEL = "Proposal"
        const val SUPERSEDES = "SUPERSEDES"
        const val AUTO = "auto"
        val PAYLOAD = object : TypeReference<Map<String, Any?>>() {}
    }
}
