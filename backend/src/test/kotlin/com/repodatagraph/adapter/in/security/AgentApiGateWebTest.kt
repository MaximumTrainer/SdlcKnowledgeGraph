package com.repodatagraph.adapter.`in`.security

import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.`in`.graphql.agent.AgentGraphQlController
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQueries
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQuery
import com.repodatagraph.config.AgentProperties
import com.repodatagraph.domain.model.ServicePrincipal
import com.repodatagraph.domain.model.ServicePrincipalKind
import com.repodatagraph.domain.port.`in`.ResourceOwners
import com.repodatagraph.domain.port.`in`.ServicePrincipalUseCase
import com.repodatagraph.domain.port.`in`.SourceFreshnessUseCase
import graphql.ExecutionInput
import graphql.ExecutionResultImpl
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.graphql.ExecutionGraphQlService
import org.springframework.graphql.support.DefaultExecutionGraphQlResponse
import org.springframework.http.MediaType
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import reactor.core.publisher.Mono
import java.time.Instant

/**
 * The agent query API behind the gate (#31 FR1, ADR-0020): the persisted document is what the policy
 * judges, the shipped policy keeps people on `/graphql` (`agents.api`), and a document above a
 * reader's clearance is refused as it would be on `/graphql`.
 */
@WebMvcTest(
    controllers = [AgentGraphQlController::class],
    properties = ["sdlc.auth.issuer-uri=https://issuer.example.test/realms/sdlc"],
)
@Import(SecurityConfig::class, AgentApiGateWebTest.Fixtures::class)
class AgentApiGateWebTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var jwtDecoder: JwtDecoder

    @MockitoBean
    private lateinit var servicePrincipals: ServicePrincipalUseCase

    @MockitoBean
    @Suppress("UnusedPrivateProperty")
    private lateinit var owners: ResourceOwners

    @MockitoBean
    private lateinit var graphQl: ExecutionGraphQlService

    @MockitoBean
    @Suppress("UnusedPrivateProperty")
    private lateinit var freshness: SourceFreshnessUseCase

    @MockitoBean
    @Suppress("UnusedPrivateProperty")
    private lateinit var audit: AgentQueryAudit

    @TestConfiguration
    @EnableConfigurationProperties(AgentProperties::class)
    class Fixtures {
        @Bean
        fun limiter(properties: AgentProperties) = AgentRateLimiter(properties)

        @Bean
        fun queries() =
            PersistedQueries(
                listOf(
                    PersistedQuery.of("findNode", "query findNode(\$id: ID!) {\n  node(id: \$id) {\n    id\n  }\n}\n", "A node by id"),
                    PersistedQuery.of(
                        "whoOwns",
                        "query whoOwns(\$nodeId: ID!) {\n  owners(nodeId: \$nodeId) {\n    node {\n      id\n    }\n  }\n}\n",
                        "Who owns a node",
                    ),
                ),
            )
    }

    private fun token(
        value: String,
        subject: String,
        vararg claims: Pair<String, Any>,
    ): String {
        val jwt =
            Jwt
                .withTokenValue(value)
                .header("alg", "RS256")
                .subject(subject)
                .issuer("https://issuer.example.test/realms/sdlc")
                .issuedAt(Instant.parse("2026-01-01T00:00:00Z"))
                .expiresAt(Instant.parse("2099-01-01T00:00:00Z"))
                .claims { it.putAll(claims) }
                .build()
        whenever(jwtDecoder.decode(value)).thenReturn(jwt)
        return "Bearer $value"
    }

    private fun agent(vararg roles: String): String {
        whenever(servicePrincipals.resolve("copilot")).thenReturn(
            ServicePrincipal("copilot", "platform", null, "dan", Instant.parse("2026-01-01T00:00:00Z"), kind = ServicePrincipalKind.AGENT),
        )
        val claims = mutableListOf<Pair<String, Any>>("azp" to "copilot", "scope" to "graph:read")
        if (roles.isNotEmpty()) claims += "sdlc_roles" to roles.toList()
        return token("agent", "copilot", *claims.toTypedArray())
    }

    private fun run(
        bearer: String,
        query: String,
    ) = mockMvc.perform(
        post("/graphql/agent")
            .header("Authorization", bearer)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"id": "$query", "variables": {"id": "Team:platform", "nodeId": "Team:platform"}}"""),
    )

    private fun answersNothing() {
        whenever(graphQl.execute(any())).thenReturn(
            Mono.just(
                DefaultExecutionGraphQlResponse(
                    ExecutionInput.newExecutionInput("{ __typename }").build(),
                    ExecutionResultImpl.newExecutionResult().data(mapOf("node" to null)).build(),
                ),
            ),
        )
    }

    @Test
    fun `a person is sent to graphql, naming the rule`() {
        run(token("user", "vera", "scope" to "graph:read", "sdlc_roles" to listOf("viewer")), "findNode")
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error").value("policy denied"))
            .andExpect(jsonPath("$.policy").value("agents.api"))
        verify(graphQl, never()).execute(any())
    }

    @Test
    fun `an agent runs a query the policy can filter, whatever its clearance`() {
        answersNothing()

        run(agent("agent-reader"), "findNode").andExpect(status().isOk)
    }

    @Test
    fun `a query the policy cannot filter is answered only to an agent cleared for everything`() {
        run(agent("agent-reader"), "whoOwns")
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.policy").value("sensitivity.unfiltered"))

        answersNothing()
        run(agent(), "whoOwns").andExpect(status().isOk)
    }

    @Test
    fun `a token without graph read is refused for want of the scope`() {
        whenever(servicePrincipals.resolve("copilot")).thenReturn(
            ServicePrincipal("copilot", "platform", null, "dan", Instant.parse("2026-01-01T00:00:00Z"), kind = ServicePrincipalKind.AGENT),
        )
        run(token("agent", "copilot", "azp" to "copilot", "scope" to "profile"), "findNode")
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error").value("insufficient scope"))
    }
}
