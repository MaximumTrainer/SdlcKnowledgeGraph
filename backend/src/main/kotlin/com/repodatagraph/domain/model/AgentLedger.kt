package com.repodatagraph.domain.model

import java.time.Instant
import java.util.Base64

/** Where a run stands (#78 FR1): going on, finished well or badly, or left open past the timeout. */
enum class RunStatus(
    val wireName: String,
) {
    RUNNING("running"),
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    ABANDONED("abandoned"),
    ;

    companion object {
        fun fromWireName(value: String?): RunStatus? = entries.firstOrNull { it.wireName == value }
    }
}

/** What a decision is (#78 FR1): an action, a deliberate non-action, a fact proposed, or a hand-off to a person. */
enum class DecisionKind(
    val wireName: String,
) {
    ACT("act"),
    ABSTAIN("abstain"),
    PROPOSE("propose"),
    ESCALATE("escalate"),
    ;

    companion object {
        fun fromWireName(value: String?): DecisionKind? = entries.firstOrNull { it.wireName == value }
    }
}

/** What came of a decision (#78 FR4), by the type and state of the node that names it. */
enum class OutcomeKind(
    val wireName: String,
) {
    DEPLOYMENT_SUCCEEDED("deployment.succeeded"),
    DEPLOYMENT_FAILED("deployment.failed"),
    PR_OPENED("pr.opened"),
    PR_MERGED("pr.merged"),
    PR_CLOSED("pr.closed"),
    INCIDENT_OPENED("incident.opened"),
    PROPOSAL_ACCEPTED("proposal.accepted"),
    PROPOSAL_REJECTED("proposal.rejected"),
    ;

    companion object {
        fun fromWireName(value: String?): OutcomeKind? = entries.firstOrNull { it.wireName == value }
    }
}

/** A node a run's query answered, and the query that last answered it (#78 FR3). */
data class Consulted(
    val nodeId: String,
    val query: String?,
)

/**
 * One invocation of an agent or a service (#78 FR1). [agentId] is the registered principal that
 * started it and owns it: only the same key may record decisions in it or finish it.
 */
data class AgentRun(
    val id: String,
    val agentId: String,
    val agentKind: String,
    val actorId: String?,
    val onBehalfOf: String?,
    val goal: String,
    val host: String,
    val externalRef: String?,
    val status: RunStatus,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val queryCount: Int = 0,
    val decisionCount: Int = 0,
    val consulted: List<Consulted> = emptyList(),
)

/** The blast radius and confidences an agent weighed (#78 FR1), as it reports them. */
data class RiskAssessment(
    val blastRadiusNodes: Int? = null,
    val maxConfidence: Double? = null,
    val minConfidence: Double? = null,
    val truncated: Boolean? = null,
)

/** A fact a decision relied on, stamped with what the graph said of it when the decision was recorded (#78 FR2). */
data class DecisionCitation(
    val nodeId: String,
    val query: String?,
    val confidenceSeen: Double?,
    val observedAtSeen: Instant?,
    val validToSeen: Instant?,
)

/** A relationship a decision cited (#78 FR1): an edge has no id to point at, so it is kept on the decision. */
data class DecisionEdge(
    val type: String,
    val fromId: String,
    val toId: String,
    val query: String? = null,
)

/** A node that named a decision, and what it says came of it (#78 FR4). */
data class Outcome(
    val nodeId: String,
    val outcomeKind: OutcomeKind,
    val observedAt: Instant,
)

/** One action an agent took, or deliberately declined, inside a run (#78 FR1). */
data class Decision(
    val id: String,
    val runId: String,
    val agentId: String,
    val kind: DecisionKind,
    val action: String,
    val target: String,
    val rationale: String,
    val riskAssessment: RiskAssessment?,
    val decidedAt: Instant,
    val decisionRef: String,
    val cites: List<DecisionCitation>,
    val citedEdges: List<DecisionEdge> = emptyList(),
    val outcomes: List<Outcome> = emptyList(),
) {
    /** The line to paste into a commit message or a pull request body so the outcome names this decision. */
    val trailer: String get() = "${DecisionRefMatcher.TRAILER}: $decisionRef"
}

/** A run as its starter asks for it. */
data class RunStart(
    val goal: String?,
    val host: String?,
    val externalRef: String?,
)

/** A fact cited by id, with the query that found it. */
data class CiteRequest(
    val nodeId: String?,
    val query: String?,
)

/** A decision as an agent records it; [citesAuto] copies what the run consulted instead of [cites]. */
data class DecisionSubmission(
    val kind: String?,
    val action: String?,
    val target: String?,
    val rationale: String?,
    val cites: List<CiteRequest>,
    val citesAuto: Boolean,
    val citedEdges: List<DecisionEdge>,
    val riskAssessment: RiskAssessment?,
)

/** The runs list's parameters, as read from the request. */
data class RunListQuery(
    val agentId: String?,
    val status: String?,
    val since: String?,
    val cursor: String?,
    val limit: Int,
) {
    companion object {
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 200
    }
}

/** What the runs list admits. */
data class RunFilter(
    val agentId: String?,
    val status: RunStatus?,
    val since: Instant?,
)

/** Where a page of runs ends: newest first, by start and then id. */
data class RunCursor(
    val startedAt: Instant,
    val id: String,
) {
    fun encode(): String = Base64.getUrlEncoder().withoutPadding().encodeToString("$startedAt|$id".toByteArray())

    companion object {
        /** Null when [value] is not a cursor this API wrote. */
        fun decode(value: String): RunCursor? =
            runCatching {
                val (at, id) = String(Base64.getUrlDecoder().decode(value)).split('|', limit = 2)
                RunCursor(Instant.parse(at), id)
            }.getOrNull()
    }
}

data class RunPage(
    val items: List<AgentRun>,
    val nextCursor: String? = null,
)

data class RunDetail(
    val run: AgentRun,
    val decisions: List<Decision>,
)

/** A decision and the run it was made in, as the ledger's reads return them. */
data class LedgerEntry(
    val decision: Decision,
    val run: AgentRun,
)

/** The agent activity read's parameters, as read from the request. */
data class ActivityQuery(
    val nodeId: String?,
    val depth: String?,
    val since: String?,
    val limit: String?,
)

data class ActivityItem(
    val decision: Decision,
    val run: AgentRun,
    val citedCount: Int,
    val outcomes: List<Outcome>,
)

/** The decisions touching a node (#78 FR5): [truncated] when more matched than the limit, [truncatedByPolicy] the citations withheld. */
data class AgentActivity(
    val items: List<ActivityItem>,
    val truncated: Boolean,
    val truncatedByPolicy: Int,
)

/** Whether an outcome found the decision it named, and whether linking it changed anything. */
enum class OutcomeLink { UNMATCHED, LINKED, UNCHANGED }

/**
 * What a run consulted (#78 FR3): the most recent [max] node ids, each once, the query that last
 * answered it kept with it. A node consulted again moves to the end.
 */
object ConsultedBuffer {
    fun merge(
        existing: List<Consulted>,
        added: List<Consulted>,
        max: Int,
    ): List<Consulted> {
        val merged = LinkedHashMap<String, Consulted>()
        (existing + added).forEach { consulted ->
            merged.remove(consulted.nodeId)
            merged[consulted.nodeId] = consulted
        }
        return merged.values.toList().takeLast(max)
    }
}

/** The node ids an answer names (#78 FR3): every `id` of the form `Type:key`, never an edge's `TYPE:from>to`. */
object ConsultedIds {
    private val NODE_ID = Regex("^[A-Z][A-Za-z0-9]*:.+")

    fun isNodeId(value: String): Boolean = NODE_ID.matches(value) && '>' !in value

    fun of(value: Any?): List<String> {
        val found = LinkedHashSet<String>()
        walk(value, found)
        return found.toList()
    }

    private fun walk(
        value: Any?,
        found: MutableSet<String>,
    ) {
        when (value) {
            is Map<*, *> -> {
                (value["id"] as? String)?.takeIf(::isNodeId)?.let(found::add)
                value.values.forEach { walk(it, found) }
            }
            is Iterable<*> -> value.forEach { walk(it, found) }
            else -> Unit
        }
    }
}

/**
 * Stamps a citation with the cited node's provenance as it stands (#78 FR2). A node one relationship
 * from the decision's target is seen through that relationship, as a blast radius reaches it: its
 * confidence is the lower of its own and [relationshipConfidence], the surest relationship joining them.
 */
object CitationStamper {
    fun stamp(
        nodeId: String,
        query: String?,
        provenance: Provenance,
        relationshipConfidence: Double? = null,
    ): DecisionCitation =
        DecisionCitation(
            nodeId = nodeId,
            query = query?.trim()?.ifBlank { null },
            confidenceSeen = relationshipConfidence?.let { minOf(it, provenance.confidence) } ?: provenance.confidence,
            observedAtSeen = provenance.observedAt ?: provenance.ingestedAt,
            validToSeen = provenance.validTo,
        )
}

/**
 * How an outcome names the decision behind it (#78 FR4): a field holding the bare correlation id, or
 * the trailer pasted whole, and a `Sdlc-Decision: <ref>` line in a commit message or a pull request
 * body. A ref is up to [MAX_LENGTH] letters, digits, dots, underscores and hyphens.
 */
object DecisionRefMatcher {
    const val TRAILER = "Sdlc-Decision"
    private const val MAX_LENGTH = 128
    private val REF = Regex("^[A-Za-z0-9._-]{1,$MAX_LENGTH}$")
    private val LINE =
        Regex("^\\s*$TRAILER:\\s*([A-Za-z0-9._-]{1,$MAX_LENGTH})\\s*$", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    /** The ref a field holds, bare or as the trailer. */
    fun of(value: String?): String? {
        val text = value?.trim()?.ifBlank { null } ?: return null
        return inText(text) ?: text.takeIf(REF::matches)
    }

    /** The ref the last `Sdlc-Decision:` line of [text] names, as trailers are read. */
    fun inText(text: String?): String? =
        text
            ?.replace("\r\n", "\n")
            ?.let { LINE.findAll(it).lastOrNull() }
            ?.groupValues
            ?.get(1)
}

/** What a node naming a decision says came of it (#78 FR4), by its type and its own status. */
object OutcomeKindMapper {
    private val FAILED = setOf("FAILED", "FAILURE", "ERROR", "ROLLED_BACK")
    private val SUCCEEDED = setOf("SUCCESS", "SUCCEEDED")

    fun of(
        type: String,
        props: Map<String, Any?>,
    ): OutcomeKind? =
        when (type) {
            "Deployment" -> deployment(props["status"]?.toString()?.uppercase())
            "PullRequest" -> pullRequest(props["state"]?.toString()?.lowercase(), props["mergedAt"] != null)
            "Incident" -> OutcomeKind.INCIDENT_OPENED
            "Proposal" ->
                when (props["status"]?.toString()) {
                    "accepted" -> OutcomeKind.PROPOSAL_ACCEPTED
                    "rejected" -> OutcomeKind.PROPOSAL_REJECTED
                    else -> null
                }
            else -> null
        }

    private fun deployment(status: String?): OutcomeKind? =
        when (status) {
            in SUCCEEDED -> OutcomeKind.DEPLOYMENT_SUCCEEDED
            in FAILED -> OutcomeKind.DEPLOYMENT_FAILED
            else -> null
        }

    private fun pullRequest(
        state: String?,
        merged: Boolean,
    ): OutcomeKind =
        when {
            state == "merged" || merged -> OutcomeKind.PR_MERGED
            state == "closed" -> OutcomeKind.PR_CLOSED
            else -> OutcomeKind.PR_OPENED
        }

    /** The types a decision's outcome may be. */
    val OUTCOME_TYPES = setOf("Deployment", "PullRequest", "Incident", "Proposal")
}
