package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.model.DerivedEvent
import com.repodatagraph.domain.port.out.DerivedEventLog
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Repository

/**
 * Logs derived events (#89, ADR-0024) on the change log they were derived from, in one statement with
 * derivation's new position, which is kept on the log's counter node as `derivedThrough`.
 *
 * The statement goes ahead only while the position is where the batch began: a round that lost the
 * race, or ran against a log since removed, writes nothing. An event whose id the log already holds
 * is left out, and the rest go through [ChangeLogCypher.emit] like any other change, so they take
 * their sequences from the same counter, under the same lock, in commit order.
 */
@Repository
class Neo4jDerivedEventLog(
    private val neo4jClient: Neo4jClient,
    private val attribution: ChangeAttribution,
) : DerivedEventLog {
    override fun derivedThrough(): Long =
        neo4jClient
            .query(
                """
                OPTIONAL MATCH (feed:${ChangeLogCypher.FEED_LABEL} { key: '${ChangeLogCypher.FEED_KEY}' })
                RETURN coalesce(feed.$POSITION, 0) AS through
                """.trimIndent(),
            ).fetch()
            .one()
            .map { (it["through"] as? Number)?.toLong() ?: 0L }
            .orElse(0L)

    override fun append(
        from: Long,
        through: Long,
        events: List<DerivedEvent>,
    ): Int? =
        neo4jClient
            .query(
                """
                MATCH (feed:${ChangeLogCypher.FEED_LABEL} { key: '${ChangeLogCypher.FEED_KEY}' })
                WHERE coalesce(feed.$POSITION, 0) = ${'$'}from
                SET feed.$POSITION = ${'$'}through
                WITH [c IN ${'$'}cf_changes
                      WHERE NOT EXISTS { MATCH (logged:${ChangeLogCypher.LABEL} { $EVENT_ID: c.facts.$EVENT_ID }) }] AS fresh
                ${ChangeLogCypher.emit("fresh", "fresh")}
                RETURN size(fresh) AS appended
                """.trimIndent(),
            ).bindAll(
                attribution.of(null) +
                    mapOf(
                        "from" to from,
                        "through" to through,
                        "cf_changes" to events.distinctBy { it.facts.eventId }.map(::change),
                    ),
            ).fetch()
            .one()
            .map { (it["appended"] as? Number)?.toInt() }
            .orElse(null)

    /** The change map [ChangeLogCypher.emit] logs, with the event's own attribution and facts. */
    private fun change(event: DerivedEvent): Map<String, Any?> {
        val facts = event.facts
        return mapOf(
            "op" to event.op.wireName,
            "targetType" to event.targetType,
            "targetKey" to event.targetKey,
            "changed" to emptyList<String>(),
            "subjectId" to event.subjectId,
            "subjectKind" to event.subjectKind,
            "sourceSystem" to event.sourceSystem,
            "syncRunId" to event.syncRunId,
            "facts" to
                mapOf(
                    EVENT_ID to facts.eventId,
                    "deploymentId" to facts.deploymentId,
                    "environmentKey" to facts.environmentKey,
                    "environmentTier" to facts.environmentTier,
                    "status" to facts.status,
                    "deployedAt" to ProvenanceMapper.storable(facts.deployedAt),
                    "workItemUri" to facts.workItemUri,
                    "changeSha" to facts.changeSha,
                    "workItems" to facts.workItems,
                    "lineage" to facts.lineage,
                    "sourceId" to facts.sourceId,
                    "causedBy" to facts.causedBy,
                ),
        )
    }

    companion object {
        /** The property a derived event's id is kept in, unique among the log's events. */
        const val EVENT_ID = "eventId"

        /** Where derivation has read the log to, on the log's counter node. */
        const val POSITION = "derivedThrough"
    }
}
