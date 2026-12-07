package com.repodatagraph.application.agents

import com.repodatagraph.domain.exception.LedgerNodesNotFoundException
import com.repodatagraph.domain.exception.LedgerValidationException
import com.repodatagraph.domain.exception.NotAnAgentException
import com.repodatagraph.domain.exception.RunFinishedException
import com.repodatagraph.domain.exception.RunNotFoundException
import com.repodatagraph.domain.exception.RunNotOwnedException
import com.repodatagraph.domain.model.ActivityQuery
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.CiteRequest
import com.repodatagraph.domain.model.Consulted
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionSubmission
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.LedgerEntry
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.OutcomeKind
import com.repodatagraph.domain.model.OutcomeLink
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.RunCursor
import com.repodatagraph.domain.model.RunFilter
import com.repodatagraph.domain.model.RunStart
import com.repodatagraph.domain.model.RunStatus
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.FilterResult
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.out.AgentLedgerStore
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.observability.AgentLedgerMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The ledger's use cases (#78, ADR-0026) over an in-memory store: who may start a run, what a
 * decision must name and how its citations are stamped, a run's ownership and its one finish, what a
 * run consulted, abandoning a run left open, and the policy's cut of a citation from the activity read.
 */
class AgentRunServiceTest {
    private var now = Instant.parse("2026-12-01T10:00:00Z")
    private val clock =
        object : Clock() {
            override fun getZone() = ZoneOffset.UTC

            override fun withZone(zone: java.time.ZoneId?) = this

            override fun instant() = now
        }
    private val store = InMemoryLedger()
    private val graph = mock<GraphStore>()
    private val policy = mock<PolicyDecisionPoint>()
    private var subject = Subject("copilot", SubjectKind.AGENT, setOf("graph:read"), listOf("agent-reader"))
    private var sequence = 0
    private val meters = SimpleMeterRegistry()
    private val service =
        AgentRunService(
            store = store,
            graphStore = graph,
            subjects = { subject },
            policy = policy,
            settings = AgentLedgerSettings(runTimeout = Duration.ofHours(6), maxConsulted = 3, maxCites = 5),
            metrics = AgentLedgerMetrics(meters),
            clock = clock,
            ids = { "id-${++sequence}" },
        )

    private val sharedLibSeen = Instant.parse("2026-11-30T09:00:00Z")

    init {
        node("Repository:github.com/acme/payments", 1.0)
        node("Repository:github.com/acme/shared-lib", 0.95)
        node("Team:payments-team", 1.0)
    }

    @Test
    fun `an agent starts a run in its own name, running from now`() {
        val run = service.start(RunStart("bump shared-lib", "github-actions", null))

        assertEquals("copilot", run.agentId)
        assertEquals("agent", run.agentKind)
        assertEquals(RunStatus.RUNNING, run.status)
        assertEquals(now, run.startedAt)
        assertEquals(run, store.findRun(run.id))
        assertEquals(
            1.0,
            meters
                .get("sdlc.agent.runs")
                .tags("agent", "copilot", "status", "running")
                .counter()
                .count(),
        )
    }

    @Test
    fun `a service may start one, and a person may not`() {
        subject = Subject("deploy-bot", SubjectKind.SERVICE)
        assertEquals("service", service.start(RunStart("promote", "github-actions", null)).agentKind)

        subject = Subject("alice", SubjectKind.USER, roles = listOf("admin"))
        assertThrows<NotAnAgentException> { service.start(RunStart("promote", "laptop", null)) }
    }

    @Test
    fun `a run needs a goal and a host within their bounds`() {
        val refused = assertThrows<LedgerValidationException> { service.start(RunStart("x".repeat(1001), " ", "not a url")) }

        assertEquals(setOf("goal", "host", "externalRef"), refused.errors.map { it.field }.toSet())
    }

    @Test
    fun `a decision stamps each citation with what the graph held when it was recorded`() {
        val run = service.start(RunStart("bump shared-lib", "github-actions", null))
        now = now.plusSeconds(60)

        val decision =
            service.decide(
                run.id,
                submission(cites = listOf(CiteRequest("Repository:github.com/acme/shared-lib", "blastRadius"))),
            )

        assertEquals(now, decision.decidedAt)
        assertEquals("copilot", decision.agentId)
        assertEquals("Sdlc-Decision: ${decision.decisionRef}", decision.trailer)
        val citation = decision.cites.single()
        assertEquals(0.95, citation.confidenceSeen)
        assertEquals(sharedLibSeen, citation.observedAtSeen)
        assertEquals("blastRadius", citation.query)
        assertEquals(1, store.findRun(run.id)!!.decisionCount)
    }

    @Test
    fun `a target or a citation the graph does not hold is refused, naming each`() {
        val run = service.start(RunStart("g", "h", null))

        val refused =
            assertThrows<LedgerNodesNotFoundException> {
                service.decide(run.id, submission(target = "Repository:x/y/gone", cites = listOf(CiteRequest("Team:nobody", null))))
            }

        assertEquals(listOf("Repository:x/y/gone", "Team:nobody"), refused.missing)
        assertTrue(store.decisions.isEmpty())
    }

    @Test
    fun `a decision names its kind, an action and a rationale within their bounds`() {
        val run = service.start(RunStart("g", "h", null))

        val refused =
            assertThrows<LedgerValidationException> {
                service.decide(run.id, submission(kind = "pause", action = "a".repeat(201), rationale = "r".repeat(2001)))
            }

        assertEquals(setOf("kind", "action", "rationale"), refused.errors.map { it.field }.toSet())
    }

    @Test
    fun `only the key that started a run writes to it, and only while it runs`() {
        val run = service.start(RunStart("g", "h", null))
        assertThrows<RunNotFoundException> { service.decide("nope", submission()) }

        subject = Subject("other-bot", SubjectKind.AGENT)
        assertThrows<RunNotOwnedException> { service.decide(run.id, submission()) }
        assertThrows<RunNotOwnedException> { service.consulted(run.id, listOf("Team:payments-team"), "whoOwns") }

        subject = Subject("copilot", SubjectKind.AGENT)
        service.finish(run.id, "succeeded")
        assertThrows<RunFinishedException> { service.decide(run.id, submission()) }
        assertThrows<RunFinishedException> { service.finish(run.id, "failed") }
    }

    @Test
    fun `a run finishes as succeeded, failed or abandoned, never as running`() {
        val run = service.start(RunStart("g", "h", null))

        assertThrows<LedgerValidationException> { service.finish(run.id, "running") }
        assertThrows<LedgerValidationException> { service.finish(run.id, null) }
        val finished = service.finish(run.id, "failed")

        assertEquals(RunStatus.FAILED, finished.status)
        assertEquals(now, finished.finishedAt)
    }

    @Test
    fun `cites auto copies what the run consulted that the graph still holds`() {
        val run = service.start(RunStart("g", "h", null))
        service.consulted(run.id, listOf("Repository:github.com/acme/payments", "Team:payments-team", "Team:gone"), "whoOwns")

        val decision = service.decide(run.id, submission(citesAuto = true))

        assertEquals(listOf("Repository:github.com/acme/payments", "Team:payments-team"), decision.cites.map { it.nodeId })
        assertEquals(listOf("whoOwns", "whoOwns"), decision.cites.map { it.query })
    }

    @Test
    fun `what a run consulted is bounded, and each query counted`() {
        val run = service.start(RunStart("g", "h", null))

        service.consulted(run.id, listOf("A:1", "A:2"), "q1")
        service.consulted(run.id, listOf("A:3", "A:4"), "q2")

        val held = store.findRun(run.id)!!
        assertEquals(listOf("A:2", "A:3", "A:4"), held.consulted.map { it.nodeId })
        assertEquals(2, held.queryCount)
    }

    @Test
    fun `a run left open past the timeout is abandoned, and a newer one is not`() {
        val old = service.start(RunStart("old", "h", null))
        now = now.plus(Duration.ofHours(5))
        val recent = service.start(RunStart("recent", "h", null))
        now = now.plus(Duration.ofHours(2))

        service.abandonStale()

        assertEquals(RunStatus.ABANDONED, store.findRun(old.id)!!.status)
        assertEquals(now, store.findRun(old.id)!!.finishedAt)
        assertEquals(RunStatus.RUNNING, store.findRun(recent.id)!!.status)
    }

    @Test
    fun `the activity read leaves out a citation the reader may not see, and counts it`() {
        val run = service.start(RunStart("g", "h", null))
        service.decide(
            run.id,
            submission(
                cites =
                    listOf(
                        CiteRequest("Repository:github.com/acme/shared-lib", "blastRadius"),
                        CiteRequest("Team:payments-team", "whoOwns"),
                    ),
            ),
        )
        whenever(policy.filter(any<FilterRequest>())).thenAnswer { call ->
            val request = call.getArgument<FilterRequest>(0)
            val (seen, hidden) = request.items.partition { it.type != "Team" }
            FilterResult(seen.associate { it.id to emptyList() }, hidden.map { it.id })
        }

        val activity = service.activity(ActivityQuery("Repository:github.com/acme/payments", null, null, null))

        val item = activity.items.single()
        assertEquals(listOf("Repository:github.com/acme/shared-lib"), item.decision.cites.map { it.nodeId })
        assertEquals(2, item.citedCount)
        assertEquals(1, activity.truncatedByPolicy)
    }

    @Test
    fun `the activity read's parameters are bounded`() {
        assertThrows<LedgerValidationException> { service.activity(ActivityQuery(null, null, null, null)) }
        assertThrows<LedgerValidationException> { service.activity(ActivityQuery("Repository:x/y/z", "2", null, null)) }
        assertThrows<LedgerValidationException> { service.activity(ActivityQuery("Repository:x/y/z", null, "yesterday", null)) }
        assertThrows<LedgerValidationException> { service.activity(ActivityQuery("Repository:x/y/z", null, null, "0")) }
    }

    private fun submission(
        kind: String = "act",
        action: String = "open-pr",
        target: String = "Repository:github.com/acme/payments",
        rationale: String = "1 dependent, confidence 0.95",
        cites: List<CiteRequest> = emptyList(),
        citesAuto: Boolean = false,
    ) = DecisionSubmission(kind, action, target, rationale, cites, citesAuto, emptyList(), null)

    private fun node(
        id: String,
        confidence: Double,
    ) {
        val key = NodeKey.parse(id)
        val provenance =
            Provenance(
                sourceSystem = "github",
                ingestedAt = sharedLibSeen,
                observedAt = sharedLibSeen,
                confidence = confidence,
                validFrom = sharedLibSeen,
            )
        whenever(graph.findNode(key)).thenReturn(GraphNode(key, emptyMap(), provenance))
    }

    /** The store as the service relies on it, in memory. */
    private class InMemoryLedger : AgentLedgerStore {
        val runs = linkedMapOf<String, AgentRun>()
        val decisions = mutableListOf<Decision>()

        override fun createRun(run: AgentRun) {
            runs[run.id] = run
        }

        override fun findRun(id: String) = runs[id]

        override fun finishRun(
            id: String,
            status: RunStatus,
            at: Instant,
        ): Boolean {
            val run = runs[id]?.takeIf { it.status == RunStatus.RUNNING } ?: return false
            runs[id] = run.copy(status = status, finishedAt = at)
            return true
        }

        override fun recordConsulted(
            id: String,
            expectedQueryCount: Int,
            consulted: List<Consulted>,
        ): Boolean {
            val run = runs[id]?.takeIf { it.queryCount == expectedQueryCount } ?: return false
            runs[id] = run.copy(consulted = consulted, queryCount = run.queryCount + 1)
            return true
        }

        override fun createDecision(decision: Decision) {
            decisions += decision
            runs.computeIfPresent(decision.runId) { _, run -> run.copy(decisionCount = run.decisionCount + 1) }
        }

        override fun decisionsOf(runId: String) = decisions.filter { it.runId == runId }

        override fun runs(
            filter: RunFilter,
            after: RunCursor?,
            limit: Int,
        ) = runs.values.toList().take(limit)

        override fun activity(
            nodeId: String,
            depth: Int,
            since: Instant?,
            limit: Int,
        ) = decisions.filter { it.target == nodeId }.map { LedgerEntry(it, runs.getValue(it.runId)) }.take(limit)

        override fun precedingDecisions(
            targets: Set<String>,
            outcomeOf: String,
            after: Instant?,
            before: Instant,
        ) = emptyList<LedgerEntry>()

        override fun linkOutcome(
            decisionRef: String,
            nodeId: String,
            kind: OutcomeKind,
            observedAt: Instant,
        ) = OutcomeLink.UNMATCHED

        override fun abandonStartedBefore(
            cutoff: Instant,
            at: Instant,
        ): List<AgentRun> {
            val stale = runs.values.filter { it.status == RunStatus.RUNNING && it.startedAt.isBefore(cutoff) }
            stale.forEach { runs[it.id] = it.copy(status = RunStatus.ABANDONED, finishedAt = at) }
            return stale
        }
    }
}
