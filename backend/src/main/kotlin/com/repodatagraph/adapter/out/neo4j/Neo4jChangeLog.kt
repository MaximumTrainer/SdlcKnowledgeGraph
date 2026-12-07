package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.DerivedFacts
import com.repodatagraph.domain.port.out.ChangeLog
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * The change log's read side (#76): its events in sequence order, where it stands, and trimming it.
 * The events are written by the stores, in the statements that make their changes
 * ([ChangeLogCypher]).
 */
@Repository
class Neo4jChangeLog(
    private val neo4jClient: Neo4jClient,
) : ChangeLog {
    override fun head(): ChangeLogHead =
        neo4jClient
            .query(
                """
                OPTIONAL MATCH (feed:${ChangeLogCypher.FEED_LABEL} { key: '${ChangeLogCypher.FEED_KEY}' })
                RETURN coalesce(feed.sequence, 0) AS latest, coalesce(feed.oldestSequence, 1) AS oldest
                """.trimIndent(),
            ).fetch()
            .one()
            .map { ChangeLogHead(long(it["latest"]), long(it["oldest"])) }
            .orElse(ChangeLogHead(0, 1))

    override fun after(
        sequence: Long,
        limit: Int,
    ): List<ChangeEvent> =
        neo4jClient
            .query(
                """
                MATCH (e:${ChangeLogCypher.LABEL}) WHERE e.sequence > ${'$'}after
                RETURN e { .* } AS e ORDER BY e.sequence LIMIT ${'$'}limit
                """.trimIndent(),
            ).bindAll(mapOf("after" to sequence, "limit" to limit.toLong()))
            .fetch()
            .all()
            .mapNotNull { row -> event(row["e"]) }

    override fun firstAtOrAfter(instant: Instant): Long? =
        neo4jClient
            .query(
                """
                MATCH (e:${ChangeLogCypher.LABEL}) WHERE e.occurredAt >= ${'$'}at
                RETURN min(e.sequence) AS first
                """.trimIndent(),
            ).bindAll(mapOf("at" to ProvenanceMapper.storable(instant)))
            .fetch()
            .one()
            .map { (it["first"] as? Number)?.toLong() }
            .orElse(null)

    /**
     * Removes every event up to the newest that occurred before [before], in batches, then moves the
     * oldest sequence past them. Up to the newest rather than only those older than the cutoff, so the
     * log stays one unbroken run of sequences even if two commits' clocks disagreed.
     */
    override fun trim(before: Instant): Long {
        val upTo =
            neo4jClient
                .query(
                    "MATCH (e:${ChangeLogCypher.LABEL}) WHERE e.occurredAt < ${'$'}before RETURN max(e.sequence) AS upTo",
                ).bindAll(mapOf("before" to ProvenanceMapper.storable(before)))
                .fetch()
                .one()
                .map { (it["upTo"] as? Number)?.toLong() }
                .orElse(null) ?: return 0
        var removed = 0L
        do {
            val batch =
                neo4jClient
                    .query(
                        """
                        MATCH (e:${ChangeLogCypher.LABEL}) WHERE e.sequence <= ${'$'}upTo
                        WITH e LIMIT ${'$'}batch
                        DELETE e
                        RETURN count(*) AS removed
                        """.trimIndent(),
                    ).bindAll(mapOf("upTo" to upTo, "batch" to TRIM_BATCH))
                    .fetchAs(Long::class.javaObjectType)
                    .one()
                    .orElse(0L)
            removed += batch
        } while (batch == TRIM_BATCH)
        neo4jClient
            .query(
                """
                MATCH (feed:${ChangeLogCypher.FEED_LABEL} { key: '${ChangeLogCypher.FEED_KEY}' })
                SET feed.oldestSequence = CASE WHEN coalesce(feed.oldestSequence, 1) > ${'$'}upTo
                                               THEN feed.oldestSequence ELSE ${'$'}upTo + 1 END
                """.trimIndent(),
            ).bindAll(mapOf("upTo" to upTo))
            .run()
        return removed
    }

    @Suppress("UNCHECKED_CAST")
    private fun event(value: Any?): ChangeEvent? {
        val e = value as? Map<String, Any?>
        val op = e?.let { ChangeOp.fromWireName(it["op"]?.toString().orEmpty()) }
        if (e == null || op == null) return null
        val edgeType = e["edgeType"]?.toString()
        return ChangeEvent(
            sequence = long(e["sequence"]),
            occurredAt = ProvenanceMapper.instant(e["occurredAt"]) ?: Instant.EPOCH,
            op = op,
            targetType = e["targetType"]?.toString().orEmpty(),
            targetKey = e["targetKey"]?.toString().orEmpty(),
            changedProperties = (e["changedProperties"] as? List<*>).orEmpty().map { it.toString() },
            edge = edgeType?.let { ChangedEdge(it, e["edgeFromId"].toString(), e["edgeToId"].toString()) },
            subjectId = e["subjectId"]?.toString() ?: SYSTEM,
            subjectKind = e["subjectKind"]?.toString() ?: SYSTEM,
            sourceSystem = e["sourceSystem"]?.toString(),
            syncRunId = e["syncRunId"]?.toString(),
            derived = derived(e),
        )
    }

    /** A derived event's facts (#89), which only a derived event has; null for any other. */
    private fun derived(e: Map<String, Any?>): DerivedFacts? {
        val eventId = e[Neo4jDerivedEventLog.EVENT_ID]?.toString() ?: return null
        return DerivedFacts(
            eventId = eventId,
            deploymentId = e["deploymentId"]?.toString().orEmpty(),
            environmentKey = e["environmentKey"]?.toString().orEmpty(),
            environmentTier = e["environmentTier"]?.toString().orEmpty(),
            status = e["status"]?.toString().orEmpty(),
            deployedAt = ProvenanceMapper.instant(e["deployedAt"]),
            workItemUri = e["workItemUri"]?.toString(),
            changeSha = e["changeSha"]?.toString(),
            workItems = (e["workItems"] as? List<*>).orEmpty().map { it.toString() },
            lineage = e["lineage"]?.toString().orEmpty(),
            sourceId = e["sourceId"]?.toString(),
            causedBy = (e["causedBy"] as? Number)?.toLong(),
        )
    }

    private fun long(value: Any?): Long = (value as? Number)?.toLong() ?: 0L

    private companion object {
        const val TRIM_BATCH = 10_000L
        const val SYSTEM = "system"
    }
}
