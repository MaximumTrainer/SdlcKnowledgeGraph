package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.exception.NodeNotFoundException
import com.repodatagraph.domain.model.EnvironmentStatus
import com.repodatagraph.domain.model.EnvironmentTier
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.model.WorkItemState
import com.repodatagraph.domain.model.WorkItemStatus
import com.repodatagraph.domain.port.`in`.WorkItemStatusUseCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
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
 * The HTTP contract of `GET /api/v1/work-items/status` (#89, FR5): a work item's state in each
 * environment, computed by the derivation that publishes the lifecycle events, so a consumer that
 * missed some can reconcile. The work item is named by its URI in a query parameter, as for its
 * deployments (#85). The use case is mocked; what the states are is the derivation's business.
 */
@WebMvcTest(WorkItemStatusController::class)
class WorkItemStatusControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var useCase: WorkItemStatusUseCase

    private val workItem =
        GraphNode(
            NodeKey("ExternalWorkItem", URI),
            mapOf("uri" to URI, "system" to "chorus", "externalKey" to "CH-42"),
            Provenance.manual(Instant.parse("2026-09-13T10:00:00Z")),
        )

    @Test
    fun `answers the work item's state in each environment, with the deployment that decided it`() {
        whenever(useCase.statusOf(URI)).thenReturn(
            WorkItemStatus(
                workItem,
                listOf(
                    EnvironmentStatus(
                        environmentKey = "production",
                        tier = EnvironmentTier.PRODUCTION,
                        state = WorkItemState.LIVE,
                        deploymentId = DEPLOYMENT,
                        deployedAt = Instant.parse("2026-09-13T11:00:00Z"),
                        changeShas = listOf("a1b2c3"),
                    ),
                    EnvironmentStatus("staging", EnvironmentTier.OTHER, WorkItemState.NEVER_DEPLOYED, null, null, emptyList()),
                ),
            ),
        )

        mockMvc
            .perform(get("/api/v1/work-items/status").param("uri", URI))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.workItem.id").value("ExternalWorkItem:$URI"))
            .andExpect(jsonPath("$.workItem.uri").value(URI))
            .andExpect(jsonPath("$.workItem.externalKey").value("CH-42"))
            .andExpect(jsonPath("$.environments.length()").value(2))
            .andExpect(jsonPath("$.environments[0].environment.id").value("Environment:production"))
            .andExpect(jsonPath("$.environments[0].environment.key").value("production"))
            .andExpect(jsonPath("$.environments[0].environment.tier").value("production"))
            .andExpect(jsonPath("$.environments[0].state").value("live"))
            .andExpect(jsonPath("$.environments[0].deploymentId").value(DEPLOYMENT))
            .andExpect(jsonPath("$.environments[0].deployedAt").value("2026-09-13T11:00:00Z"))
            .andExpect(jsonPath("$.environments[0].changes[0]").value("a1b2c3"))
            .andExpect(jsonPath("$.environments[1].state").value("never_deployed"))
            .andExpect(jsonPath("$.environments[1].environment.tier").value("other"))
            .andExpect(jsonPath("$.environments[1].deploymentId").doesNotExist())
            .andExpect(jsonPath("$.environments[1].changes").isEmpty)
    }

    @Test
    fun `a work item no deployment has reached is 200 with no environments, not 404`() {
        whenever(useCase.statusOf(URI)).thenReturn(WorkItemStatus(workItem, emptyList()))

        mockMvc
            .perform(get("/api/v1/work-items/status").param("uri", URI))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.environments").isEmpty)
    }

    @Test
    fun `every state is written as the events and the issue name it`() {
        val states = WorkItemState.entries.map { it.wire }

        assertEquals(listOf("live", "regressed", "never_deployed", "unknown"), states)
    }

    @Test
    fun `a work item the graph does not hold is 404 naming it`() {
        whenever(useCase.statusOf("chorus://task/nothing"))
            .thenThrow(NodeNotFoundException(listOf(NodeKey("ExternalWorkItem", "chorus://task/nothing"))))

        mockMvc
            .perform(get("/api/v1/work-items/status").param("uri", "chorus://task/nothing"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("node not found"))
            .andExpect(jsonPath("$.missing[0]").value("ExternalWorkItem:chorus://task/nothing"))
    }

    @Test
    fun `a missing uri is 400 naming it`() {
        whenever(useCase.statusOf(null)).thenThrow(InvalidQueryParameterException("uri", "uri is required"))

        mockMvc
            .perform(get("/api/v1/work-items/status"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("uri"))
    }

    private companion object {
        const val URI = "chorus://task/01JABC"
        const val DEPLOYMENT = "Deployment:acme/payments:1.4.0#production#1789297200"
    }
}
