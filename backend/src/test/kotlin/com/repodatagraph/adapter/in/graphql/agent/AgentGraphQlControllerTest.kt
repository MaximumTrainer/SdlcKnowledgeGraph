package com.repodatagraph.adapter.`in`.graphql.agent

import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentQueryEvent
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.`in`.security.PolicyTally
import com.repodatagraph.config.AgentProperties
import com.repodatagraph.domain.model.SourceLag
import com.repodatagraph.domain.policy.PolicyStatus
import com.repodatagraph.domain.port.`in`.SourceFreshnessUseCase
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import graphql.ExecutionInput
import graphql.ExecutionResultImpl
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.graphql.ExecutionGraphQlRequest
import org.springframework.graphql.ExecutionGraphQlService
import org.springframework.graphql.support.DefaultExecutionGraphQlResponse
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import reactor.core.publisher.Mono
import java.time.Duration
import java.time.Instant

/**
 * `POST /graphql/agent` (#31 FR1, FR3 to FR5, FR10): only persisted queries, addressed by hash, name
 * or the APQ extension; bounded in depth, complexity and results; rate limited per caller; and every
 * answer says which query it was, which policy decided it, how fresh each source is and what was cut.
 */
@WebMvcTest(
    controllers = [AgentGraphQlController::class],
    properties = [
        "sdlc.agents.max-depth=6",
        "sdlc.agents.max-results=2",
        "sdlc.agents.rate-limit.requests-per-minute=1",
        "sdlc.agents.rate-limit.burst=3",
    ],
)
@Import(AgentGraphQlControllerTest.Fixtures::class)
class AgentGraphQlControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var queries: PersistedQueries

    @MockitoBean
    private lateinit var graphQl: ExecutionGraphQlService

    @MockitoBean
    private lateinit var policy: PolicyDecisionPoint

    @MockitoBean
    private lateinit var freshness: SourceFreshnessUseCase

    @MockitoBean
    private lateinit var audit: AgentQueryAudit

    /** The settings are bound as the application binds them, from application.yml and the properties above. */
    @TestConfiguration
    @EnableConfigurationProperties(AgentProperties::class)
    class Fixtures {
        @Bean
        fun limiter(properties: AgentProperties) = AgentRateLimiter(properties)

        @Bean
        fun queries() =
            PersistedQueries(
                listOf(
                    PersistedQuery.of("whoOwns", WHO_OWNS, "Who owns a node"),
                    PersistedQuery.of("deepProbe", DEEP, "Deeper than any agent may go"),
                ),
            )
    }

    @BeforeEach
    fun policyAndFreshness() {
        whenever(policy.status()).thenReturn(
            PolicyStatus("sdlc-authz", "sdlc-authz-1.1.0", Instant.EPOCH, "embedded-wasm", "UP", "closed", "classpath"),
        )
        whenever(freshness.lag()).thenReturn(
            listOf(SourceLag("github", Duration.ofHours(1), Instant.EPOCH, Duration.ofSeconds(90), false)),
        )
    }

    private fun answers(data: Map<String, Any?>) {
        whenever(graphQl.execute(any())).thenAnswer {
            PolicyTally.add(1)
            val input = ExecutionInput.newExecutionInput(WHO_OWNS).build()
            Mono.just(DefaultExecutionGraphQlResponse(input, ExecutionResultImpl.newExecutionResult().data(data).build()))
        }
    }

    private fun send(
        body: String,
        from: String = "127.0.0.1",
    ) = mockMvc.perform(
        post("/graphql/agent").contentType(MediaType.APPLICATION_JSON).content(body).with { it.apply { remoteAddr = from } },
    )

    private val whoOwnsId get() = queries.byName("whoOwns")!!.id

    @Test
    fun `an inline query is refused`() {
        send("""{"query": "{ repositories { id } }"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("persisted_query_required"))
        verify(graphQl, never()).execute(any())
    }

    @Test
    fun `an unknown hash is not found`() {
        send("""{"id": "${"0".repeat(64)}"}""")
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("persisted_query_not_found"))
        val event = argumentCaptor<AgentQueryEvent>()
        verify(audit).record(event.capture())
        // Whatever a caller sends, the counter's name label stays one of a fixed list.
        org.junit.jupiter.api.Assertions
            .assertEquals("unknown", event.firstValue.name)
    }

    @Test
    fun `a persisted query runs with its variables and says what it was, how fresh and what was cut`() {
        answers(mapOf("owners" to mapOf("owners" to listOf(1, 2, 3))))

        send("""{"id": "$whoOwnsId", "variables": {"nodeId": "Repository:github.com/acme/payments"}}""")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.owners.owners.length()").value(2))
            .andExpect(jsonPath("$.extensions.meta.persistedQueryId").value(whoOwnsId))
            .andExpect(jsonPath("$.extensions.meta.persistedQueryName").value("whoOwns"))
            .andExpect(jsonPath("$.extensions.meta.policyRevision").value("sdlc-authz-1.1.0"))
            .andExpect(jsonPath("$.extensions.meta.freshness.github").value(90))
            .andExpect(jsonPath("$.extensions.meta.truncatedByPolicy").value(1))
            .andExpect(jsonPath("$.extensions.meta.truncatedByLimit").value(1))

        val request = argumentCaptor<ExecutionGraphQlRequest>()
        verify(graphQl).execute(request.capture())
        org.junit.jupiter.api.Assertions
            .assertEquals(WHO_OWNS, request.firstValue.document)
        org.junit.jupiter.api.Assertions.assertEquals(
            mapOf("nodeId" to "Repository:github.com/acme/payments"),
            request.firstValue.variables,
        )
        val event = argumentCaptor<AgentQueryEvent>()
        verify(audit).record(event.capture())
        org.junit.jupiter.api.Assertions
            .assertEquals("whoOwns", event.firstValue.name)
        org.junit.jupiter.api.Assertions
            .assertEquals(whoOwnsId, event.firstValue.persistedQueryId)
    }

    @Test
    fun `the APQ extension and the name address a query too`() {
        answers(mapOf("owners" to null))

        send("""{"extensions": {"persistedQuery": {"version": 1, "sha256Hash": "$whoOwnsId"}}}""").andExpect(status().isOk)
        send("""{"id": "whoOwns"}""")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.extensions.meta.persistedQueryId").value(whoOwnsId))
    }

    @Test
    fun `a query deeper than the limit is refused before it runs`() {
        send("""{"id": "deepProbe"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("max_depth_exceeded"))
        verify(graphQl, never()).execute(any())
    }

    @Test
    fun `a caller over its rate is told when to come back`() {
        answers(mapOf("owners" to null))
        // A caller of its own: the other tests here draw on the bucket of the address they come from.
        repeat(3) { send("""{"id": "whoOwns"}""", from = "10.9.9.9").andExpect(status().isOk) }

        send("""{"id": "whoOwns"}""", from = "10.9.9.9")
            .andExpect(status().isTooManyRequests)
            .andExpect(header().exists("Retry-After"))
            .andExpect(jsonPath("$.error").value("rate_limited"))
    }

    private companion object {
        const val WHO_OWNS =
            "query whoOwns(\$nodeId: ID!) {\n  owners(nodeId: \$nodeId) {\n    owners {\n      confidence\n    }\n  }\n}\n"
        const val DEEP =
            "query deepProbe {\n  a {\n    b {\n      c {\n        d {\n          e {\n            f {\n              g\n" +
                "            }\n          }\n        }\n      }\n    }\n  }\n}\n"
    }
}
