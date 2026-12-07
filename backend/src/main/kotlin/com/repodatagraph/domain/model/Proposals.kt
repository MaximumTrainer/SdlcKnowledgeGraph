package com.repodatagraph.domain.model

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import java.time.Duration
import java.time.Instant
import java.util.Base64

/** Whether a proposal asserts a node or a relationship (#74). */
enum class ProposalKind(
    val wireName: String,
) {
    NODE("node"),
    EDGE("edge"),
    ;

    companion object {
        fun fromWireName(value: String?): ProposalKind? = entries.firstOrNull { it.wireName == value }
    }
}

/** Where a proposal stands (#74): waiting for a person, decided, or replaced by a later proposal of its fact. */
enum class ProposalStatus(
    val wireName: String,
) {
    PENDING("pending"),
    ACCEPTED("accepted"),
    REJECTED("rejected"),
    SUPERSEDED("superseded"),
    ;

    companion object {
        fun fromWireName(value: String?): ProposalStatus? = entries.firstOrNull { it.wireName == value }
    }
}

/** Whether accepting a proposal creates its fact or changes properties of one the graph already holds. */
enum class ProposalOp(
    val wireName: String,
) {
    CREATE("create"),
    UPDATE("update"),
    ;

    companion object {
        fun fromWireName(value: String?): ProposalOp? = entries.firstOrNull { it.wireName == value }
    }
}

/**
 * The fact a proposal asserts: a node's type and properties, or a relationship's type, properties and
 * ends as `Type:key` ids; and whether it creates the fact or updates one held.
 */
data class ProposalPayload(
    val type: String,
    val props: Map<String, Any?>,
    val fromId: String? = null,
    val toId: String? = null,
    val op: ProposalOp = ProposalOp.CREATE,
)

/**
 * A fact an agent, a service or a person proposed rather than wrote (#74, ADR-0025): what it
 * asserts, who proposed it and how sure they were, why, and where it stands. [targetKey] is what it is
 * about, so two proposals of one fact meet on one key.
 */
data class Proposal(
    val id: String,
    val kind: ProposalKind,
    val payload: ProposalPayload,
    val status: ProposalStatus,
    val targetKey: String,
    val proposedBy: String,
    val proposedByKind: String,
    val confidence: Double,
    val rationale: String?,
    val evidence: List<String>,
    val createdAt: Instant,
    val decidedAt: Instant? = null,
    val decidedBy: String? = null,
    val reason: String? = null,
    val supersedes: String? = null,
    val warnings: List<String> = emptyList(),
    /** The agent decision this proposal carries out (#78); its acceptance or rejection is that decision's outcome. */
    val decisionRef: String? = null,
) {
    /** The source system its provenance names: the proposer, unless a person proposed it. */
    val sourceSystem: String get() = sourceSystemOf(proposedByKind, proposedBy)

    /** The proposer as an operator names it in configuration and an audit record names it: `kind:id`. */
    val proposer: String get() = "$proposedByKind:$proposedBy"

    companion object {
        /** `agent:copilot`, `service:github-connector`; a person's word is `manual`, as a direct write's is. */
        fun sourceSystemOf(
            kind: String,
            id: String,
        ): String = if (kind == "user") Provenance.MANUAL else "$kind:$id"
    }
}

/** What a proposal is about (#74, FR4): a node's id, or a relationship's type and the ids of its two ends. */
object TargetKey {
    fun node(key: NodeKey): String = key.id

    fun edge(
        type: String,
        from: NodeKey,
        to: NodeKey,
    ): String = "$type:${from.id}>${to.id}"
}

/** A proposal as submitted, before anything about it is checked. */
data class ProposalSubmission(
    val kind: String?,
    val type: String?,
    val props: Map<String, Any?> = emptyMap(),
    val fromId: String? = null,
    val toId: String? = null,
    val confidence: Double?,
    val rationale: String? = null,
    val evidence: List<String> = emptyList(),
    val force: Boolean = false,
    val decisionRef: String? = null,
)

/** The fact an accepted proposal wrote: the node's id, or for a relationship its target key and the edge. */
data class AppliedFact(
    val id: String,
    val edge: ChangedEdge?,
)

/** A decided proposal, with what accepting it wrote. */
data class ProposalDecision(
    val proposal: Proposal,
    val created: AppliedFact?,
)

/** The queue as asked for over HTTP, unparsed, so a malformed parameter is refused naming it. */
data class ProposalListQuery(
    val status: String? = null,
    val type: String? = null,
    val proposedBy: String? = null,
    val cursor: String? = null,
    val limit: Int = DEFAULT_LIMIT,
) {
    companion object {
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 200
    }
}

/** One page of the queue, and the cursor to the next when there is one. */
data class ProposalPage(
    val items: List<Proposal>,
    val nextCursor: String? = null,
)

/** Which proposals a page holds: by status, by the type proposed, by proposer (its id or `kind:id`). */
data class ProposalFilter(
    val status: ProposalStatus?,
    val type: String?,
    val proposedBy: String?,
)

/** Where a page ends, in creation order: the last proposal's creation instant and id. */
data class ProposalCursor(
    val createdAt: Instant,
    val id: String,
) {
    fun encode(): String = ENCODER.encodeToString("$createdAt$SEPARATOR$id".toByteArray())

    companion object {
        private const val SEPARATOR = "|"
        private val ENCODER = Base64.getUrlEncoder().withoutPadding()

        /** The cursor [value] encodes; refused naming `cursor` when it encodes none. */
        fun decode(value: String): ProposalCursor =
            runCatching {
                val text = String(Base64.getUrlDecoder().decode(value))
                val (at, id) = text.split(SEPARATOR, limit = 2)
                require(id.isNotBlank())
                ProposalCursor(Instant.parse(at), id)
            }.getOrElse { throw InvalidQueryParameterException("cursor", "cursor is not one this API gave") }
    }
}

/** What the gauges read: how many proposals wait, and how many have waited too long. */
data class ProposalCounts(
    val pending: Long,
    val stale: Long,
)

/** The fact a proposal is about, as the graph holds it: its id, and whether the proposal would change it. */
data class Asserted(
    val id: String,
    val changes: Boolean,
)

/** Whether a proposal may join the queue, and if not, what stands in its way (#74, FR4, FR5). */
sealed interface ProposalVerdict {
    data class Create(
        val op: ProposalOp,
        val supersedes: String?,
    ) : ProposalVerdict

    data class Exists(
        val existingId: String,
    ) : ProposalVerdict

    data class PreviouslyRejected(
        val proposalId: String,
        val reason: String?,
    ) : ProposalVerdict

    data class AlreadyAsserted(
        val id: String,
    ) : ProposalVerdict
}

/**
 * The queue's rules, pure (#74, FR4, FR5). The queue never holds two proposals of one fact; a
 * rejection is a tombstone for [ttl], so the same fact is not proposed again while it holds, unless
 * the proposer forces it with evidence the rejection did not weigh; and a fact the graph already holds
 * is proposed only to change it.
 */
object ProposalRules {
    @Suppress("LongParameterList") // Everything the verdict rests on, so the rule stays pure.
    fun verdict(
        pending: Proposal?,
        rejected: Proposal?,
        asserted: Asserted?,
        evidence: List<String>,
        force: Boolean,
        now: Instant,
        ttl: Duration,
    ): ProposalVerdict {
        if (pending != null) return ProposalVerdict.Exists(pending.id)
        val tombstone = rejected?.takeIf { it.decidedAt != null && it.decidedAt.plus(ttl).isAfter(now) }
        val reopens = tombstone != null && force && evidence.toSet() != tombstone.evidence.toSet()
        return when {
            tombstone != null && !reopens -> ProposalVerdict.PreviouslyRejected(tombstone.id, tombstone.reason)
            asserted != null && !asserted.changes -> ProposalVerdict.AlreadyAsserted(asserted.id)
            else -> ProposalVerdict.Create(if (asserted != null) ProposalOp.UPDATE else ProposalOp.CREATE, tombstone?.id)
        }
    }
}

/**
 * When a proposal may land without a curator (#74, FR8): only where an operator turned it on, at or
 * above [minConfidence], from a proposer [allowedSubjects] names, by its id or as `kind:id`. Off by
 * default, and an empty list names nobody.
 */
data class AutoAcceptPolicy(
    val enabled: Boolean = false,
    val minConfidence: Double = DEFAULT_MIN_CONFIDENCE,
    val allowedSubjects: Set<String> = emptySet(),
) {
    fun applies(proposal: Proposal): Boolean =
        enabled &&
            proposal.confidence >= minConfidence &&
            allowedSubjects.any { it == proposal.proposer || it == proposal.proposedBy }

    companion object {
        const val DEFAULT_MIN_CONFIDENCE = 0.98
    }
}
