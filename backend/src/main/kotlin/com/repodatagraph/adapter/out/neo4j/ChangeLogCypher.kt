package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.application.changefeed.ChangeFeedSettings
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.out.CurrentSubject
import org.springframework.stereotype.Component

/**
 * The change log's write side (#76, FR1), as a Cypher fragment each mutating statement ends with, so
 * an event is written in the transaction that makes its change: both commit, or neither does.
 *
 * The fragment takes a list of changes - maps of `op`, `targetType`, `targetKey`, `changed`, and for
 * an edge `edgeType`, `edgeFromId` and `edgeToId` - and drops those about a type the log leaves out.
 * A derived event (#89) also brings its own attribution (`subjectId`, `subjectKind`, `sourceSystem`,
 * `syncRunId`), which takes the place of the statement's, and the facts it is about (`facts`), set on
 * the event as they are.
 * If any remain it takes the write lock on the one ChangeFeed node *before* reading its counter, so a
 * concurrent writer waits for this one to commit and then reads the counter this one left: sequences
 * are handed out in commit order, without gaps or repeats. It comes last in its statement, after the
 * statement's own locks, so every writer takes the counter's lock last and none can deadlock on it.
 *
 * An event names the properties that changed, never their values.
 */
internal object ChangeLogCypher {
    const val LABEL = "ChangeEvent"
    const val FEED_LABEL = "ChangeFeed"
    const val FEED_KEY = "changefeed"

    /**
     * Logs the changes [changes] - a Cypher expression for a list of change maps - in a subquery
     * importing [carry], the variables the expression reads. It changes nothing about the rows of the
     * statement it ends.
     */
    fun emit(
        carry: String,
        changes: String,
    ): String =
        """
        CALL ($carry) {
          WITH [c IN ($changes) WHERE c IS NOT NULL AND NOT c.targetType IN ${'$'}cf_excluded
                AND NOT coalesce(split(c.edgeToId, ':')[0], '') IN ${'$'}cf_excluded] AS changes
          WITH changes WHERE size(changes) > 0
          MERGE (feed:$FEED_LABEL { key: '$FEED_KEY' })
            ON CREATE SET feed.id = '$FEED_LABEL:$FEED_KEY', feed.sequence = 0, feed.oldestSequence = 1
          SET feed.lockedAt = datetime.realtime()
          WITH feed, changes, coalesce(feed.sequence, 0) AS base, datetime.realtime() AS occurredAt
          SET feed.sequence = base + size(changes)
          WITH base, changes, occurredAt
          UNWIND range(0, size(changes) - 1) AS i
          WITH base + i + 1 AS sequence, changes[i] AS c, occurredAt
          CREATE (event:$LABEL {
            key: toString(sequence), id: '$LABEL:' + toString(sequence), sequence: sequence, occurredAt: occurredAt,
            op: c.op, targetType: c.targetType, targetKey: c.targetKey,
            edgeType: c.edgeType, edgeFromId: c.edgeFromId, edgeToId: c.edgeToId,
            changedProperties: coalesce(c.changed, []),
            subjectId: coalesce(c.subjectId, ${'$'}cf_subjectId), subjectKind: coalesce(c.subjectKind, ${'$'}cf_subjectKind),
            sourceSystem: coalesce(c.sourceSystem, ${'$'}cf_sourceSystem), syncRunId: coalesce(c.syncRunId, ${'$'}cf_syncRunId),
            prov_sourceSystem: '$SELF', prov_ingestedAt: occurredAt, prov_validFrom: occurredAt,
            prov_confidence: 1.0, prov_inferred: false
          })
          SET event += coalesce(c.facts, {})
        }
        """.trimIndent()

    /** A statement of its own that logs `${'$'}cf_changes`, for a store running several in one transaction. */
    val STANDALONE: String = emit("", "${'$'}cf_changes")

    /** The parameter [STANDALONE] logs: one change map per change, as [nodeChange] describes them. */
    fun changes(vararg changes: Map<String, Any?>): Map<String, Any?> = mapOf("cf_changes" to changes.toList())

    /** The change map of a node's change, for [emit]: `{op: ..., targetType: ..., ...}` in Cypher. */
    fun nodeChange(
        op: String,
        type: String,
        key: String,
        changed: String = "[]",
    ): String = "{ op: $op, targetType: $type, targetKey: $key, changed: $changed }"

    /** The change map of an edge's change, for [emit], about its [from] end. */
    fun edgeChange(
        op: String,
        edgeType: String,
        from: String,
        to: String,
        changed: String = "[]",
    ): String =
        "{ op: $op, targetType: labels($from)[0], targetKey: $from.key, edgeType: $edgeType, " +
            "edgeFromId: $from.id, edgeToId: $to.id, changed: $changed }"

    /** The graph's own name as a source, on the provenance of what it writes about itself. */
    const val SELF = "sdlc-knowledge-graph"
}

/**
 * Who a change is attributed to, and the parameters [ChangeLogCypher.emit] reads: the writer its
 * provenance names; else the subject of the request making it; else the system itself, for what the
 * application does on its own, such as retiring facts a sync no longer reports.
 */
@Component
class ChangeAttribution(
    private val subjects: CurrentSubject,
    settings: ChangeFeedSettings,
) {
    private val excluded = settings.excludedTypes.toList()

    fun of(provenance: Provenance?): Map<String, Any?> {
        val writer = provenance?.writtenBy
        val (id, kind) =
            if (writer != null) {
                writer to (provenance.principalType ?: SubjectKind.USER.wireName)
            } else {
                current()
            }
        return mapOf(
            "cf_excluded" to excluded,
            "cf_subjectId" to id,
            "cf_subjectKind" to kind,
            "cf_sourceSystem" to provenance?.sourceSystem,
            "cf_syncRunId" to provenance?.syncRunId,
        )
    }

    /** For a change with no provenance of its own: the current subject, and [sourceSystem] when known. */
    fun current(sourceSystem: String?): Map<String, Any?> = of(null) + ("cf_sourceSystem" to sourceSystem)

    private fun current(): Pair<String, String> {
        val subject = runCatching { subjects.current() }.getOrNull()
        return if (subject == null || subject.kind == SubjectKind.ANONYMOUS) {
            SYSTEM to SYSTEM
        } else {
            subject.id to subject.kind.wireName
        }
    }

    private companion object {
        const val SYSTEM = "system"
    }
}
