package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.LedgerNodesNotFoundException
import com.repodatagraph.domain.exception.LedgerValidationException
import com.repodatagraph.domain.exception.NotAnAgentException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.RunFinishedException
import com.repodatagraph.domain.exception.RunNotFoundException
import com.repodatagraph.domain.exception.RunNotOwnedException
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionCitation
import com.repodatagraph.domain.model.DecisionKind
import com.repodatagraph.domain.model.DecisionSubmission
import com.repodatagraph.domain.model.Outcome
import com.repodatagraph.domain.model.OutcomeKind
import com.repodatagraph.domain.model.RiskAssessment
import com.repodatagraph.domain.model.RunDetail
import com.repodatagraph.domain.model.RunListQuery
import com.repodatagraph.domain.model.RunPage
import com.repodatagraph.domain.model.RunStart
import com.repodatagraph.domain.model.RunStatus
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * The HTTP contract of the agent decision ledger (#78, ADR-0026): a run started by an agent or a
 * service, the decisions recorded in it with the facts they cite, its finish, and the reads the admin
 * screen makes. Every refusal's shape - a person starting a run, a cited node the graph does not
 * hold, another key's run, a run already finished - is held here. The use case is mocked.
 */
@WebMvcTest(AgentRunController::class)
class AgentRunControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var useCase: AgentLedgerUseCase

    private val run =
        AgentRun(
            id = RUN,
            agentId = "copilot",
            agentKind = "agent",
            actorId = "copilot",
            onBehalfOf = null,
            goal = "bump shared-lib in payments",
            host = "github-actions",
            externalRef = "https://github.com/acme/payments/actions/runs/1",
            status = RunStatus.RUNNING,
            startedAt = Instant.parse("2026-12-01T10:00:00Z"),
            finishedAt = null,
            queryCount = 2,
            decisionCount = 1,
        )

    private val decision =
        Decision(
            id = DECISION,
            runId = RUN,
            agentId = "copilot",
            kind = DecisionKind.ACT,
            action = "open-pr",
            target = "Repository:github.com/acme/payments",
            rationale = "1 dependent, confidence 0.95",
            riskAssessment = RiskAssessment(blastRadiusNodes = 2, maxConfidence = 0.95, minConfidence = 0.9, truncated = false),
            decidedAt = Instant.parse("2026-12-01T10:05:00Z"),
            decisionRef = REF,
            cites =
                listOf(
                    DecisionCitation(
                        nodeId = "Repository:github.com/acme/shared-lib",
                        query = "blastRadius",
                        confidenceSeen = 0.95,
                        observedAtSeen = Instant.parse("2026-11-30T09:00:00Z"),
                        validToSeen = null,
                    ),
                ),
            outcomes =
                listOf(
                    Outcome(
                        "Deployment:ghcr.io/acme/payments#production",
                        OutcomeKind.DEPLOYMENT_FAILED,
                        Instant.parse("2026-12-01T11:00:00Z"),
                    ),
                ),
        )

    @Test
    fun `a run is 201 with its id, the agent that started it and running`() {
        whenever(useCase.start(any())).thenReturn(run)

        mockMvc
            .perform(
                post("/api/v1/agent-runs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """{"goal": "bump shared-lib in payments", "host": "github-actions",
                           "externalRef": "https://github.com/acme/payments/actions/runs/1"}""",
                    ),
            ).andExpect(status().isCreated)
            .andExpect(jsonPath("$.id").value(RUN))
            .andExpect(jsonPath("$.agentId").value("copilot"))
            .andExpect(jsonPath("$.agentKind").value("agent"))
            .andExpect(jsonPath("$.status").value("running"))
            .andExpect(jsonPath("$.host").value("github-actions"))
            .andExpect(jsonPath("$.startedAt").value("2026-12-01T10:00:00Z"))
            .andExpect(jsonPath("$.finishedAt").doesNotExist())

        val started = argumentCaptor<RunStart>()
        verify(useCase).start(started.capture())
        assertEquals(
            RunStart("bump shared-lib in payments", "github-actions", "https://github.com/acme/payments/actions/runs/1"),
            started.firstValue,
        )
    }

    @Test
    fun `a person is not an agent run, and is told so as the policy would`() {
        whenever(useCase.start(any())).thenThrow(NotAnAgentException("user"))

        mockMvc
            .perform(post("/api/v1/agent-runs").contentType(MediaType.APPLICATION_JSON).content("""{"goal": "g", "host": "laptop"}"""))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error").value("policy denied"))
            .andExpect(jsonPath("$.policy").value("agents.ledger"))
    }

    @Test
    fun `an invalid run names its fields`() {
        whenever(useCase.start(any())).thenThrow(LedgerValidationException(listOf(PropertyError("goal", "goal is required"))))

        mockMvc
            .perform(post("/api/v1/agent-runs").contentType(MediaType.APPLICATION_JSON).content("""{"host": "laptop"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errors[0].field").value("goal"))
    }

    @Test
    fun `a decision is 201 with its id, its correlation id and the trailer to paste`() {
        whenever(useCase.decide(eq(RUN), any())).thenReturn(decision)

        mockMvc
            .perform(
                post("/api/v1/agent-runs/$RUN/decisions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"kind": "act", "action": "open-pr", "target": "Repository:github.com/acme/payments",
                         "rationale": "1 dependent, confidence 0.95",
                         "cites": [{"nodeId": "Repository:github.com/acme/shared-lib", "query": "blastRadius"}],
                         "citedEdges": [{"type": "DEPENDS_ON", "fromId": "Repository:github.com/acme/payments",
                                         "toId": "Repository:github.com/acme/shared-lib"}],
                         "riskAssessment": {"blastRadiusNodes": 2, "maxConfidence": 0.95, "minConfidence": 0.9, "truncated": false}}
                        """.trimIndent(),
                    ),
            ).andExpect(status().isCreated)
            .andExpect(jsonPath("$.id").value(DECISION))
            .andExpect(jsonPath("$.decisionRef").value(REF))
            .andExpect(jsonPath("$.trailer").value("Sdlc-Decision: $REF"))
            .andExpect(jsonPath("$.kind").value("act"))
            .andExpect(jsonPath("$.cites[0].nodeId").value("Repository:github.com/acme/shared-lib"))
            .andExpect(jsonPath("$.cites[0].confidenceSeen").value(0.95))
            .andExpect(jsonPath("$.cites[0].observedAtSeen").value("2026-11-30T09:00:00Z"))
            .andExpect(jsonPath("$.cites[0].query").value("blastRadius"))
            .andExpect(jsonPath("$.riskAssessment.blastRadiusNodes").value(2))

        val submitted = argumentCaptor<DecisionSubmission>()
        verify(useCase).decide(eq(RUN), submitted.capture())
        assertEquals("open-pr", submitted.firstValue.action)
        assertEquals(false, submitted.firstValue.citesAuto)
        assertEquals(
            "blastRadius",
            submitted.firstValue.cites
                .single()
                .query,
        )
        assertEquals(
            "DEPENDS_ON",
            submitted.firstValue.citedEdges
                .single()
                .type,
        )
        assertEquals(2, submitted.firstValue.riskAssessment?.blastRadiusNodes)
    }

    @Test
    fun `cites auto asks for what the run consulted`() {
        whenever(useCase.decide(eq(RUN), any())).thenReturn(decision)

        mockMvc
            .perform(
                post("/api/v1/agent-runs/$RUN/decisions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"kind": "act", "action": "open-pr", "target": "Repository:x/y/z", "rationale": "r", "cites": "auto"}"""),
            ).andExpect(status().isCreated)

        val submitted = argumentCaptor<DecisionSubmission>()
        verify(useCase).decide(eq(RUN), submitted.capture())
        assertEquals(true, submitted.firstValue.citesAuto)
    }

    @Test
    fun `a target or a citation the graph does not hold is 404 naming each`() {
        whenever(useCase.decide(eq(RUN), any())).thenThrow(LedgerNodesNotFoundException(listOf("Repository:github.com/acme/nowhere")))

        mockMvc
            .perform(
                post("/api/v1/agent-runs/$RUN/decisions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"kind": "act", "action": "open-pr", "target": "Repository:github.com/acme/nowhere", "rationale": "r"}"""),
            ).andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("nodes not found"))
            .andExpect(jsonPath("$.missing[0]").value("Repository:github.com/acme/nowhere"))
    }

    @Test
    fun `another key's run is 403, an unknown one 404 and a finished one 409`() {
        whenever(useCase.decide(eq("theirs"), any())).thenThrow(RunNotOwnedException("theirs"))
        whenever(useCase.decide(eq("gone"), any())).thenThrow(RunNotFoundException("gone"))
        whenever(useCase.decide(eq("done"), any())).thenThrow(RunFinishedException("done", RunStatus.SUCCEEDED))
        val body = """{"kind": "abstain", "action": "no-change", "target": "Repository:x/y/z", "rationale": "too wide"}"""

        mockMvc
            .perform(post("/api/v1/agent-runs/theirs/decisions").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error").value("not your run"))
        mockMvc
            .perform(post("/api/v1/agent-runs/gone/decisions").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("run not found"))
        mockMvc
            .perform(post("/api/v1/agent-runs/done/decisions").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("run finished"))
            .andExpect(jsonPath("$.status").value("succeeded"))
    }

    @Test
    fun `finishing a run is 200 with its status and when`() {
        val finished = run.copy(status = RunStatus.SUCCEEDED, finishedAt = Instant.parse("2026-12-01T10:30:00Z"))
        whenever(useCase.finish(RUN, "succeeded")).thenReturn(finished)

        mockMvc
            .perform(post("/api/v1/agent-runs/$RUN/finish").contentType(MediaType.APPLICATION_JSON).content("""{"status": "succeeded"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("succeeded"))
            .andExpect(jsonPath("$.finishedAt").value("2026-12-01T10:30:00Z"))
    }

    @Test
    fun `what an agent read elsewhere is recorded as consulted`() {
        mockMvc
            .perform(
                post("/api/v1/agent-runs/$RUN/consulted")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"nodeIds": ["Team:payments-team"], "query": "who_owns"}"""),
            ).andExpect(status().isNoContent)

        verify(useCase).consulted(RUN, listOf("Team:payments-team"), "who_owns")
    }

    @Test
    fun `the runs are listed a page at a time, filtered`() {
        whenever(useCase.runs(any())).thenReturn(RunPage(listOf(run), "next"))

        mockMvc
            .perform(get("/api/v1/agent-runs?agentId=copilot&status=running&since=2026-12-01T00:00:00Z&limit=10"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(RUN))
            .andExpect(jsonPath("$.items[0].decisionCount").value(1))
            .andExpect(jsonPath("$.items[0].queryCount").value(2))
            .andExpect(jsonPath("$.nextCursor").value("next"))

        val query = argumentCaptor<RunListQuery>()
        verify(useCase).runs(query.capture())
        assertEquals(RunListQuery("copilot", "running", "2026-12-01T00:00:00Z", null, 10), query.firstValue)
    }

    @Test
    fun `one run is read with its decisions and their outcomes`() {
        whenever(useCase.run(RUN)).thenReturn(RunDetail(run, listOf(decision)))

        mockMvc
            .perform(get("/api/v1/agent-runs/$RUN"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(RUN))
            .andExpect(jsonPath("$.decisions[0].action").value("open-pr"))
            .andExpect(jsonPath("$.decisions[0].outcomes[0].outcomeKind").value("deployment.failed"))
            .andExpect(jsonPath("$.decisions[0].outcomes[0].nodeId").value("Deployment:ghcr.io/acme/payments#production"))
    }

    @Test
    fun `a filter that is not one is a 400`() {
        whenever(useCase.runs(any())).thenThrow(LedgerValidationException(listOf(PropertyError("status", "status must be one of"))))

        mockMvc
            .perform(get("/api/v1/agent-runs?status=sleeping"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errors[0].field").value("status"))
        verify(useCase).runs(anyOrNull())
    }

    private companion object {
        const val RUN = "7d2c1f0e-1b2a-4c3d-8e9f-0a1b2c3d4e5f"
        const val DECISION = "9a8b7c6d-5e4f-4a3b-8c1d-0e9f8a7b6c5d"
        const val REF = "3f2e1d0c-9b8a-4766-8544-332211009988"
    }
}
