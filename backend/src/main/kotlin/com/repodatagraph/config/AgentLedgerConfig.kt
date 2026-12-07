package com.repodatagraph.config

import com.repodatagraph.application.agents.AgentRunService
import com.repodatagraph.application.agents.OutcomeLinker
import com.repodatagraph.domain.port.out.AgentLedgerStore
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.observability.AgentLedgerMetrics
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** The agent decision ledger (#78, ADR-0026): runs and decisions, and the linking of their outcomes. */
@Configuration
class AgentLedgerConfig {
    @Bean
    @Suppress("LongParameterList") // The service's ports, as its constructor names them.
    fun agentRunService(
        store: AgentLedgerStore,
        graphStore: GraphStore,
        subjects: CurrentSubject,
        policy: PolicyDecisionPoint,
        properties: AgentProperties,
        metrics: AgentLedgerMetrics,
        clock: Clock,
    ): AgentRunService = AgentRunService(store, graphStore, subjects, policy, properties.ledger(), metrics, clock)

    @Bean
    fun outcomeLinker(
        store: AgentLedgerStore,
        metrics: AgentLedgerMetrics,
    ): OutcomeLinker = OutcomeLinker(store, metrics)
}
