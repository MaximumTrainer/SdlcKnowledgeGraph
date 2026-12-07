package com.repodatagraph.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.`in`.agent.ClientAddress
import com.repodatagraph.adapter.`in`.agent.LogAgentQueryAudit
import com.repodatagraph.adapter.`in`.graphql.agent.PersistedQueries
import com.repodatagraph.adapter.`in`.mcp.LoopbackGraphApi
import com.repodatagraph.adapter.`in`.mcp.McpCaller
import com.repodatagraph.adapter.`in`.mcp.McpEndpoint
import com.repodatagraph.adapter.`in`.mcp.McpToolCalls
import com.repodatagraph.adapter.`in`.mcp.McpToolCatalog
import com.repodatagraph.adapter.`in`.security.PolicySubjects
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.observability.RequestIdFilter
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.MDC
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.info.BuildProperties
import org.springframework.boot.web.servlet.ServletRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.io.ResourceLoader
import org.springframework.security.core.context.SecurityContextHolder

/**
 * The agent surfaces (#31, #97, ADR-0021): the persisted queries and the agent query API's bounds,
 * the rate limiter and audit both surfaces share, and the MCP server at `/mcp`.
 */
@Configuration
@EnableConfigurationProperties(AgentProperties::class)
class AgentConfig {
    @Bean
    fun persistedQueries(
        resources: ResourceLoader,
        objectMapper: ObjectMapper,
    ): PersistedQueries = PersistedQueries.load(resources.getResource(PersistedQueries.LOCATION), objectMapper)

    @Bean
    fun agentRateLimiter(properties: AgentProperties): AgentRateLimiter = AgentRateLimiter(properties)

    @Bean
    fun agentQueryAudit(meters: ObjectProvider<MeterRegistry>): AgentQueryAudit = LogAgentQueryAudit(meters.getIfAvailable())

    /**
     * The tools, checked against the registry the application loaded: a build whose tools and types
     * have parted does not start.
     */
    @Bean
    fun mcpToolCatalog(
        resources: ResourceLoader,
        objectMapper: ObjectMapper,
        registry: OntologyRegistry,
    ): McpToolCatalog = McpToolCatalog.load(resources.getResource(McpToolCatalog.LOCATION), objectMapper).also { it.verify(registry) }

    /** The MCP server, served at `/mcp` unless SDLC_MCP_ENABLED is false. */
    @Bean
    @ConditionalOnProperty(prefix = "sdlc.agents", name = ["mcp-enabled"], havingValue = "true", matchIfMissing = true)
    @Suppress("LongParameterList")
    fun mcpEndpoint(
        catalog: McpToolCatalog,
        limiter: AgentRateLimiter,
        audit: AgentQueryAudit,
        objectMapper: ObjectMapper,
        environment: Environment,
        build: ObjectProvider<BuildProperties>,
        policyProperties: PolicyProperties,
    ): ServletRegistrationBean<*> {
        val api = LoopbackGraphApi({ environment.getRequiredProperty("local.server.port", Int::class.java) }, objectMapper)
        val endpoint =
            McpEndpoint(
                catalog = catalog,
                calls = McpToolCalls(api, objectMapper),
                limiter = limiter,
                audit = audit,
                objectMapper = objectMapper,
                version = build.getIfAvailable()?.version ?: "dev",
                callerOf = { request -> callerOf(request, policyProperties) },
            )
        return ServletRegistrationBean(endpoint.servlet, McpEndpoint.PATH).apply {
            setName("mcp")
            setLoadOnStartup(1)
        }
    }

    private fun callerOf(
        request: HttpServletRequest,
        policyProperties: PolicyProperties,
    ): McpCaller {
        val subject = PolicySubjects.of(SecurityContextHolder.getContext().authentication, policyProperties)
        return McpCaller(
            authorization = request.getHeader("Authorization"),
            subject = subject.id,
            kind = subject.kind.wireName,
            requestId = MDC.get(RequestIdFilter.MDC_KEY) ?: request.getHeader(RequestIdFilter.HEADER),
            remote = ClientAddress.of(request),
            roles = subject.roles,
            runId = request.getHeader(McpToolCalls.RUN_HEADER)?.trim()?.ifBlank { null },
        )
    }
}
