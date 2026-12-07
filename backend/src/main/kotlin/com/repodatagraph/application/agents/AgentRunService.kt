package com.repodatagraph.application.agents

import com.repodatagraph.domain.exception.LedgerNodesNotFoundException
import com.repodatagraph.domain.exception.LedgerValidationException
import com.repodatagraph.domain.exception.NotAnAgentException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.RunFinishedException
import com.repodatagraph.domain.exception.RunNotFoundException
import com.repodatagraph.domain.exception.RunNotOwnedException
import com.repodatagraph.domain.exception.UnknownNodeTypeException
import com.repodatagraph.domain.model.ActivityItem
import com.repodatagraph.domain.model.ActivityQuery
import com.repodatagraph.domain.model.AgentActivity
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.CitationStamper
import com.repodatagraph.domain.model.CiteRequest
import com.repodatagraph.domain.model.Consulted
import com.repodatagraph.domain.model.ConsultedBuffer
import com.repodatagraph.domain.model.ConsultedIds
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionKind
import com.repodatagraph.domain.model.DecisionSubmission
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.LedgerEntry
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.RunCursor
import com.repodatagraph.domain.model.RunDetail
import com.repodatagraph.domain.model.RunFilter
import com.repodatagraph.domain.model.RunListQuery
import com.repodatagraph.domain.model.RunPage
import com.repodatagraph.domain.model.RunStart
import com.repodatagraph.domain.model.RunStatus
import com.repodatagraph.domain.policy.FilterItem
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
import com.repodatagraph.domain.port.out.AgentLedgerStore
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.observability.AgentLedgerMetrics
import com.repodatagraph.observability.LogEvents
import org.springframework.scheduling.annotation.Scheduled
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * The agent decision ledger (#78, ADR-0026).
 *
 * A run belongs to the agent or service that started it: only the same key records decisions in it,
 * adds to what it consulted, or finishes it, and only while it runs. A decision must name a target and
 * citations the graph holds, and each citation is stamped with the cited node's provenance as it
 * stands, so a later reader can tell what the agent saw from what the graph says now. `cites: "auto"`
 * copies what the run's queries answered. The ledger stores structured decisions and a bounded
 * rationale the agent chose to give, never prompts or model output.
 *
 * What a reader may not see is not shown: a citation of a type the policy hides from them is left out
 * of the activity read and counted, as every filtered read counts what it withheld.
 */
@Suppress("LongParameterList", "TooManyFunctions") // The ledger's ports, and one function per rule.
class AgentRunService(
    private val store: AgentLedgerStore,
    private val graphStore: GraphStore,
    private val subjects: CurrentSubject,
    private val policy: PolicyDecisionPoint,
    private val settings: AgentLedgerSettings,
    private val metrics: AgentLedgerMetrics,
    private val clock: Clock,
    private val ids: () -> String = { UUID.randomUUID().toString() },
) : AgentLedgerUseCase {
    override fun start(request: RunStart): AgentRun {
        val subject = subjects.current()
        if (subject.kind !in RECORDERS) throw NotAnAgentException(subject.kind.wireName)
        val errors = mutableListOf<PropertyError>()
        val goal = bounded(errors, "goal", request.goal, MAX_GOAL)
        val host = bounded(errors, "host", request.host, MAX_HOST)
        val externalRef = request.externalRef?.trim()?.ifBlank { null }
        if (externalRef != null && !url(externalRef)) errors += PropertyError("externalRef", "externalRef must be an http or https URL")
        if (errors.isNotEmpty()) throw LedgerValidationException(errors)
        val run =
            AgentRun(
                id = ids(),
                agentId = subject.id,
                agentKind = subject.kind.wireName,
                actorId = subject.id,
                onBehalfOf = subject.attributes[ON_BEHALF_OF]?.toString(),
                goal = checkNotNull(goal),
                host = checkNotNull(host),
                externalRef = externalRef,
                status = RunStatus.RUNNING,
                startedAt = clock.instant(),
                finishedAt = null,
            )
        store.createRun(run)
        metrics.run(run.agentId, run.status.wireName)
        LogEvents.agentRunStarted(run.id, run.agentId, run.host)
        return run
    }

    override fun decide(
        runId: String,
        submission: DecisionSubmission,
    ): Decision {
        val run = openRun(runId)
        val errors = mutableListOf<PropertyError>()
        val kind = DecisionKind.fromWireName(submission.kind)
        if (kind == null) errors += PropertyError("kind", "kind must be one of ${DecisionKind.entries.map { it.wireName }}")
        val action = bounded(errors, "action", submission.action, MAX_ACTION)
        val rationale = bounded(errors, "rationale", submission.rationale, MAX_RATIONALE)
        val target = nodeId(errors, "target", submission.target)
        val requested = cites(errors, run, submission)
        if (submission.citedEdges.size > settings.maxCites) {
            errors += PropertyError("citedEdges", "at most ${settings.maxCites} relationships may be cited")
        }
        if (errors.isNotEmpty()) throw LedgerValidationException(errors)

        val held = (listOfNotNull(target) + requested.mapNotNull { it.nodeId }).distinct().associateWith { id -> held(id) }
        val missing = held.filterValues { it == null }.keys
        if (missing.isNotEmpty()) throw LedgerNodesNotFoundException(missing.toList())
        val joined = relationships(checkNotNull(target))
        val decision =
            Decision(
                id = ids(),
                runId = run.id,
                agentId = run.agentId,
                kind = checkNotNull(kind),
                action = checkNotNull(action),
                target = checkNotNull(target),
                rationale = checkNotNull(rationale),
                riskAssessment = submission.riskAssessment,
                decidedAt = clock.instant(),
                decisionRef = ids(),
                cites =
                    requested.map {
                        val id = checkNotNull(it.nodeId)
                        CitationStamper.stamp(id, it.query, checkNotNull(held[id]).provenance, joined[id])
                    },
                citedEdges = submission.citedEdges,
            )
        store.createDecision(decision)
        metrics.decision(run.agentId, decision.kind.wireName)
        LogEvents.agentDecisionRecorded(decision.id, run.id, run.agentId, decision.kind.wireName, decision.target, decision.cites.size)
        return decision
    }

    override fun finish(
        runId: String,
        status: String?,
    ): AgentRun {
        val ending = RunStatus.fromWireName(status)?.takeIf { it != RunStatus.RUNNING }
        if (ending == null) {
            val allowed = RunStatus.entries.filter { it != RunStatus.RUNNING }.map { it.wireName }
            throw LedgerValidationException(listOf(PropertyError("status", "status must be one of $allowed")))
        }
        val run = openRun(runId)
        val now = clock.instant()
        if (!store.finishRun(run.id, ending, now)) throw finished(run.id)
        metrics.run(run.agentId, ending.wireName)
        LogEvents.agentRunFinished(run.id, run.agentId, ending.wireName)
        return run.copy(status = ending, finishedAt = now)
    }

    override fun consulted(
        runId: String,
        nodeIds: List<String>,
        query: String?,
    ) {
        val added = nodeIds.filter(ConsultedIds::isNodeId).map { Consulted(it, query?.trim()?.ifBlank { null }?.take(MAX_ACTION)) }
        var run = openRun(runId)
        // A compare-and-set on the query count, so two queries of one run landing together both count.
        repeat(CONSULTED_ATTEMPTS) {
            val merged = ConsultedBuffer.merge(run.consulted, added, settings.maxConsulted)
            if (store.recordConsulted(run.id, run.queryCount, merged)) return
            run = openRun(runId)
        }
    }

    override fun openRun(runId: String): AgentRun {
        val run = store.findRun(runId) ?: throw RunNotFoundException(runId)
        val subject = subjects.current()
        if (run.agentId != subject.id || run.agentKind != subject.kind.wireName) throw RunNotOwnedException(runId)
        if (run.status != RunStatus.RUNNING) throw RunFinishedException(runId, run.status)
        return run
    }

    override fun runs(query: RunListQuery): RunPage {
        val errors = mutableListOf<PropertyError>()
        if (query.limit !in 1..RunListQuery.MAX_LIMIT) {
            errors += PropertyError("limit", "limit must be between 1 and ${RunListQuery.MAX_LIMIT}")
        }
        val status =
            query.status?.let {
                RunStatus.fromWireName(it).also { found ->
                    if (found ==
                        null
                    ) {
                        errors += PropertyError("status", "status must be one of ${RunStatus.entries.map { s -> s.wireName }}")
                    }
                }
            }
        val since = instant(errors, "since", query.since)
        val after =
            query.cursor?.let {
                RunCursor.decode(it).also { found ->
                    if (found ==
                        null
                    ) {
                        errors += PropertyError("cursor", "cursor is not one this API wrote")
                    }
                }
            }
        if (errors.isNotEmpty()) throw LedgerValidationException(errors)
        val rows = store.runs(RunFilter(query.agentId?.ifBlank { null }, status, since), after, query.limit + 1)
        val page = rows.take(query.limit)
        val next = if (rows.size > query.limit) page.last().let { RunCursor(it.startedAt, it.id).encode() } else null
        return RunPage(page, next)
    }

    override fun run(id: String): RunDetail {
        val run = store.findRun(id) ?: throw RunNotFoundException(id)
        val decisions = store.decisionsOf(id)
        val visible = visibility(decisions.flatMap { decision -> decision.cites.map { it.nodeId } })
        return RunDetail(run, decisions.map { decision -> decision.copy(cites = decision.cites.filter { visible(it.nodeId) }) })
    }

    override fun activity(query: ActivityQuery): AgentActivity {
        val errors = mutableListOf<PropertyError>()
        val nodeId = nodeId(errors, "nodeId", query.nodeId)
        val depth = ranged(errors, "depth", query.depth, 0, 0..1)
        val since = instant(errors, "since", query.since)
        val limit = ranged(errors, "limit", query.limit, DEFAULT_ACTIVITY_LIMIT, 1..MAX_ACTIVITY_LIMIT)
        if (errors.isNotEmpty()) throw LedgerValidationException(errors)
        val rows = store.activity(checkNotNull(nodeId), depth, since, limit + 1)
        val page = rows.take(limit)
        val visible = visibility(page.flatMap { entry -> entry.decision.cites.map { it.nodeId } })
        var withheld = 0
        val items =
            page.map { entry ->
                val shown = entry.decision.cites.filter { visible(it.nodeId) }
                withheld += entry.decision.cites.size - shown.size
                ActivityItem(entry.decision.copy(cites = shown), entry.run, entry.decision.cites.size, entry.decision.outcomes)
            }
        return AgentActivity(items, truncated = rows.size > limit, truncatedByPolicy = withheld)
    }

    /**
     * What agents did to a deployment's repository or artifact before it failed (#78 FR6): the
     * decisions that acted on one of [targets] after the last success and up to the failure, and any
     * whose outcome is the deployment itself.
     */
    fun precedingDecisions(
        targets: Set<String>,
        deploymentId: String,
        after: Instant?,
        before: Instant,
    ): List<LedgerEntry> = store.precedingDecisions(targets, deploymentId, after, before)

    /** Marks every run left open past the run timeout abandoned, every abandon-interval. */
    @Scheduled(fixedDelayString = "\${sdlc.agents.abandon-interval:PT5M}", initialDelayString = "\${sdlc.agents.abandon-interval:PT5M}")
    fun abandonStale() {
        val now = clock.instant()
        store.abandonStartedBefore(now.minus(settings.runTimeout), now).forEach { run ->
            metrics.run(run.agentId, RunStatus.ABANDONED.wireName)
            LogEvents.agentRunFinished(run.id, run.agentId, RunStatus.ABANDONED.wireName)
        }
    }

    /** The facts a decision cites: those named, or what the run consulted that the graph still holds. */
    private fun cites(
        errors: MutableList<PropertyError>,
        run: AgentRun,
        submission: DecisionSubmission,
    ): List<CiteRequest> {
        val tooMany = !submission.citesAuto && submission.cites.size > settings.maxCites
        if (tooMany) errors += PropertyError("cites", "at most ${settings.maxCites} facts may be cited")
        return when {
            submission.citesAuto ->
                run.consulted
                    .filter { held(it.nodeId) != null }
                    .takeLast(settings.maxCites)
                    .map { CiteRequest(it.nodeId, it.query) }
            tooMany -> emptyList()
            else ->
                submission.cites
                    .mapIndexedNotNull { index, cite ->
                        nodeId(errors, "cites[$index].nodeId", cite.nodeId)?.let { CiteRequest(it, cite.query?.take(MAX_ACTION)) }
                    }.distinctBy { it.nodeId }
        }
    }

    /** The surest relationship joining [target] to each node one hop from it, by that node's id. */
    private fun relationships(target: String): Map<String, Double> =
        graphStore
            .findEdges(NodeKey.parse(target))
            .groupBy { it.other.key.id }
            .mapValues { (_, edges) -> edges.maxOf { it.edge.provenance.confidence } }

    /** The node [id] names, or null when the graph holds none or its type is not one the ontology declares. */
    private fun held(id: String): GraphNode? =
        try {
            graphStore.findNode(NodeKey.parse(id))
        } catch (_: UnknownNodeTypeException) {
            null
        }

    /** Which of [nodeIds] the reader's policy lets them see. */
    private fun visibility(nodeIds: List<String>): (String) -> Boolean {
        if (nodeIds.isEmpty()) return { true }
        val items = nodeIds.distinct().map { FilterItem(it, NodeKey.parse(it).type) }
        val result = policy.filter(FilterRequest(subjects.current(), items))
        return { result.visible(it) }
    }

    private fun finished(id: String): RunFinishedException = RunFinishedException(id, store.findRun(id)?.status ?: RunStatus.ABANDONED)

    private fun ranged(
        errors: MutableList<PropertyError>,
        field: String,
        value: String?,
        default: Int,
        range: IntRange,
    ): Int {
        val number = value?.trim()?.toIntOrNull()
        val valid = value == null || (number != null && number in range)
        if (!valid) errors += PropertyError(field, "$field must be between ${range.first} and ${range.last}")
        return if (valid && number != null) number else default
    }

    private fun bounded(
        errors: MutableList<PropertyError>,
        field: String,
        value: String?,
        max: Int,
    ): String? {
        val text = value?.trim()
        return when {
            text.isNullOrEmpty() -> null.also { errors += PropertyError(field, "$field is required") }
            text.length > max -> null.also { errors += PropertyError(field, "$field must be at most $max characters") }
            else -> text
        }
    }

    private fun nodeId(
        errors: MutableList<PropertyError>,
        field: String,
        value: String?,
    ): String? {
        val text = value?.trim()
        return when {
            text.isNullOrEmpty() -> null.also { errors += PropertyError(field, "$field is required") }
            !ConsultedIds.isNodeId(text) -> null.also { errors += PropertyError(field, "$field must be a node id, Type:key") }
            else -> text
        }
    }

    private fun instant(
        errors: MutableList<PropertyError>,
        field: String,
        value: String?,
    ): Instant? =
        value?.let {
            try {
                Instant.parse(it)
            } catch (_: DateTimeParseException) {
                null.also { errors += PropertyError(field, "$field must be an ISO-8601 instant") }
            }
        }

    private fun url(value: String): Boolean =
        runCatching { URI(value) }.getOrNull()?.let { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() } == true &&
            value.length <= MAX_URL

    private companion object {
        val RECORDERS = setOf(SubjectKind.AGENT, SubjectKind.SERVICE)
        const val ON_BEHALF_OF = "onBehalfOf"
        const val MAX_GOAL = 1000
        const val MAX_HOST = 100
        const val MAX_ACTION = 200
        const val MAX_RATIONALE = 2000
        const val MAX_URL = 2000
        const val CONSULTED_ATTEMPTS = 5
        const val DEFAULT_ACTIVITY_LIMIT = 50
        const val MAX_ACTIVITY_LIMIT = 200
    }
}
