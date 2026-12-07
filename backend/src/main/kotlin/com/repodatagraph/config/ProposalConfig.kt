package com.repodatagraph.config

import com.repodatagraph.application.agents.OutcomeLinker
import com.repodatagraph.application.proposals.ProposalApplier
import com.repodatagraph.application.proposals.ProposalService
import com.repodatagraph.application.proposals.ProposalValidator
import com.repodatagraph.domain.port.`in`.LinkUseCase
import com.repodatagraph.domain.port.out.CurrentPrincipal
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.domain.port.out.FactStorePort
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.ProposalStore
import com.repodatagraph.observability.ProposalMetrics
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** The review queue (#74, ADR-0025): its settings and the service. */
@Configuration
@EnableConfigurationProperties(ProposalProperties::class)
class ProposalConfig {
    @Bean
    @Suppress("LongParameterList") // The service's ports, as its constructor names them.
    fun proposalService(
        validator: ProposalValidator,
        applier: ProposalApplier,
        store: ProposalStore,
        graphStore: GraphStore,
        subjects: CurrentSubject,
        principals: CurrentPrincipal,
        policy: PolicyDecisionPoint,
        audit: FactStorePort,
        links: LinkUseCase,
        properties: ProposalProperties,
        metrics: ProposalMetrics,
        clock: Clock,
        outcomes: OutcomeLinker,
    ): ProposalService =
        ProposalService(
            validator = validator,
            applier = applier,
            store = store,
            graphStore = graphStore,
            subjects = subjects,
            principals = principals,
            policy = policy,
            audit = audit,
            links = links,
            settings = properties.settings(),
            metrics = metrics,
            clock = clock,
            outcomes = outcomes,
        )
}
