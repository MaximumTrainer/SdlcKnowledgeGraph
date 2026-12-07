package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.model.ActivityItem
import com.repodatagraph.domain.model.ActivityQuery
import com.repodatagraph.domain.model.AgentActivity
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionKind
import com.repodatagraph.domain.model.Outcome
import com.repodatagraph.domain.model.OutcomeKind
import com.repodatagraph.domain.model.RunStatus
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * `GET /api/v1/graph/agent-activity` (#78 FR5): the decisions touching a node or its neighbourhood,
 * newest first, each with the run that made it, how many facts it cited and what came of it. A
 * citation the reader may not see is left out and counted, as every filtered read counts it.
 */
@WebMvcTest(AgentActivityController::class)
class AgentActivityControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var useCase: AgentLedgerUseCase

    @Test
    fun `the activity on a node names each decision, its run, its citations and its outcomes`() {
        val run =
            AgentRun(
                id = "run-1",
                agentId = "copilot",
                agentKind = "agent",
                actorId = "copilot",
                onBehalfOf = null,
                goal = "bump shared-lib",
                host = "github-actions",
                externalRef = null,
                status = RunStatus.SUCCEEDED,
                startedAt = Instant.parse("2026-12-01T10:00:00Z"),
                finishedAt = Instant.parse("2026-12-01T10:30:00Z"),
            )
        val decision =
            Decision(
                id = "d-1",
                runId = "run-1",
                agentId = "copilot",
                kind = DecisionKind.ACT,
                action = "open-pr",
                target = "Repository:github.com/acme/payments",
                rationale = "1 dependent",
                riskAssessment = null,
                decidedAt = Instant.parse("2026-12-01T10:05:00Z"),
                decisionRef = "ref-1",
                cites = emptyList(),
            )
        val outcome =
            Outcome("Deployment:ghcr.io/acme/payments#production", OutcomeKind.DEPLOYMENT_FAILED, Instant.parse("2026-12-01T11:00:00Z"))
        whenever(useCase.activity(ActivityQuery("Repository:github.com/acme/payments", "1", "2026-12-01T00:00:00Z", "20")))
            .thenReturn(AgentActivity(listOf(ActivityItem(decision, run, citedCount = 2, outcomes = listOf(outcome))), false, 1))

        mockMvc
            .perform(
                get("/api/v1/graph/agent-activity")
                    .param("nodeId", "Repository:github.com/acme/payments")
                    .param("depth", "1")
                    .param("since", "2026-12-01T00:00:00Z")
                    .param("limit", "20"),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].decision.id").value("d-1"))
            .andExpect(jsonPath("$.items[0].decision.action").value("open-pr"))
            .andExpect(jsonPath("$.items[0].decision.trailer").value("Sdlc-Decision: ref-1"))
            .andExpect(jsonPath("$.items[0].run.id").value("run-1"))
            .andExpect(jsonPath("$.items[0].run.agentId").value("copilot"))
            .andExpect(jsonPath("$.items[0].run.host").value("github-actions"))
            .andExpect(jsonPath("$.items[0].citedCount").value(2))
            .andExpect(jsonPath("$.items[0].outcomes[0].outcomeKind").value("deployment.failed"))
            .andExpect(jsonPath("$.truncated").value(false))
            .andExpect(jsonPath("$.truncatedByPolicy").value(1))

        val asked = argumentCaptor<ActivityQuery>()
        verify(useCase).activity(asked.capture())
        assertEquals("Repository:github.com/acme/payments", asked.firstValue.nodeId)
    }
}
