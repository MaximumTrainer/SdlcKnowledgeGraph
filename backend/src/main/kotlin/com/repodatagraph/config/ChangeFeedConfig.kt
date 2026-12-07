package com.repodatagraph.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.adapter.`in`.rest.ChangeStreams
import com.repodatagraph.adapter.out.webhook.HttpWebhookSender
import com.repodatagraph.application.changefeed.ChangeFeedService
import com.repodatagraph.application.changefeed.ChangeFeedSettings
import com.repodatagraph.application.changefeed.ChangeLogRetention
import com.repodatagraph.application.changefeed.GraphNeighbourhoodResolver
import com.repodatagraph.application.changefeed.SubscriptionDispatcher
import com.repodatagraph.application.changefeed.SubscriptionService
import com.repodatagraph.application.changefeed.WebhookTargetValidator
import com.repodatagraph.application.changefeed.WorkItemLifecycleService
import com.repodatagraph.application.changefeed.WorkItemStatusService
import com.repodatagraph.application.impact.TraversalFilterBuilder
import com.repodatagraph.domain.ontology.IdentityResolver
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.DeploymentLifecycleReads
import com.repodatagraph.domain.port.out.DerivedEventLog
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.ServicePrincipalStore
import com.repodatagraph.domain.port.out.SubjectStanding
import com.repodatagraph.domain.port.out.SubscriptionStore
import com.repodatagraph.domain.port.out.WebhookSender
import com.repodatagraph.observability.ChangeFeedMetrics
import com.repodatagraph.observability.LogEvents
import org.springframework.beans.factory.DisposableBean
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * The change feed (#76, ADR-0023): its settings, the feed and subscription services, the webhook
 * dispatcher and what it posts with.
 */
@Configuration
@EnableConfigurationProperties(ChangeFeedProperties::class)
class ChangeFeedConfig {
    @Bean
    fun changeFeedSettings(properties: ChangeFeedProperties): ChangeFeedSettings = properties.settings()

    @Bean
    fun changeFeed(
        log: ChangeLog,
        policy: PolicyDecisionPoint,
        graph: GraphStore,
        settings: ChangeFeedSettings,
    ): ChangeFeedService = ChangeFeedService(log, policy, GraphNeighbourhoodResolver(graph, settings.neighbourhoodLimit), settings.maxScan)

    @Bean
    fun webhookTargetValidator(settings: ChangeFeedSettings): WebhookTargetValidator = WebhookTargetValidator(settings)

    @Bean
    fun webhookSender(properties: ChangeFeedProperties): WebhookSender =
        HttpWebhookSender(properties.deliveryTimeout, properties.connectTimeout)

    @Bean
    fun changeLogRetention(
        log: ChangeLog,
        settings: ChangeFeedSettings,
    ): ChangeLogRetention = ChangeLogRetention(log, settings.retention)

    @Bean
    @Suppress("LongParameterList") // The service's ports, as its constructor names them.
    fun subscriptionService(
        store: SubscriptionStore,
        validator: WebhookTargetValidator,
        registry: OntologyRegistry,
        log: ChangeLog,
        policy: PolicyDecisionPoint,
        clock: Clock,
    ): SubscriptionService = SubscriptionService(store, validator, registry, log, policy, clock)

    /**
     * Derives the work item lifecycle events (#89, ADR-0024) from the log, along the lineage the
     * registry's edges declare, counting each event derived.
     */
    @Bean
    @Suppress("LongParameterList") // The service's ports and settings, as its constructor names them.
    fun workItemLifecycle(
        log: ChangeLog,
        derived: DerivedEventLog,
        reads: DeploymentLifecycleReads,
        traversals: TraversalFilterBuilder,
        properties: ChangeFeedProperties,
        metrics: ChangeFeedMetrics,
    ): WorkItemLifecycleService =
        WorkItemLifecycleService(
            log,
            derived,
            reads,
            traversals::lineage,
            batchSize = properties.deriveBatchSize,
            onDerived = metrics::derived,
        )

    @Bean
    fun workItemStatus(
        graph: GraphStore,
        identityResolver: IdentityResolver,
        reads: DeploymentLifecycleReads,
        traversals: TraversalFilterBuilder,
    ): WorkItemStatusService = WorkItemStatusService(graph, identityResolver, reads, traversals::lineage)

    /**
     * A service principal or agent stands while its registration does; a user's standing is the
     * identity provider's, which the graph cannot see between their requests.
     */
    @Bean
    fun subjectStanding(principals: ServicePrincipalStore): SubjectStanding =
        SubjectStanding { subject ->
            when (subject.kind) {
                SubjectKind.SERVICE, SubjectKind.AGENT -> principals.find(subject.id)?.current == true
                else -> true
            }
        }

    @Bean
    @Suppress("LongParameterList") // The dispatcher's ports and settings, as its constructor names them.
    fun subscriptionDispatcher(
        store: SubscriptionStore,
        feed: ChangeFeedUseCase,
        log: ChangeLog,
        sender: WebhookSender,
        validator: WebhookTargetValidator,
        standing: SubjectStanding,
        settings: ChangeFeedSettings,
        metrics: ChangeFeedMetrics,
        objectMapper: ObjectMapper,
        clock: Clock,
    ): SubscriptionDispatcher =
        SubscriptionDispatcher(store, feed, log, sender, validator, standing, settings, metrics, objectMapper, clock)
}

/**
 * Runs the change feed's background work once the application is ready: the webhook dispatcher every
 * `changefeed.dispatch-interval`, the streams every `changefeed.poll-interval`, and the derivation of
 * the lifecycle events (#89) every `changefeed.derive-interval`, each on a thread of its own, so a slow receiver delays neither the streams nor the connectors' schedules. A round
 * that fails is logged; the next one is the retry.
 */
@Component
class ChangeFeedScheduler(
    private val dispatcher: SubscriptionDispatcher,
    private val streams: ChangeStreams,
    private val lifecycle: WorkItemLifecycleService,
    private val log: ChangeLog,
    private val metrics: ChangeFeedMetrics,
    private val properties: ChangeFeedProperties,
) : DisposableBean {
    private val scheduler =
        ThreadPoolTaskScheduler().apply {
            poolSize = TASKS
            setThreadNamePrefix("changefeed-")
            setWaitForTasksToCompleteOnShutdown(false)
        }

    @EventListener(ApplicationReadyEvent::class)
    fun schedule() {
        metrics.watchSequence { log.head().latestSequence }
        scheduler.initialize()
        scheduler.scheduleWithFixedDelay({ guarded(DISPATCH) { dispatcher.dispatch() } }, properties.dispatchInterval)
        scheduler.scheduleWithFixedDelay({ guarded(STREAMS) { streams.tick() } }, properties.pollInterval)
        scheduler.scheduleWithFixedDelay({ guarded(DERIVE) { derive() } }, properties.deriveInterval)
    }

    override fun destroy() = scheduler.shutdown()

    /** Derives batch after batch until derivation reaches the head of the log. */
    private fun derive() {
        while (lifecycle.deriveNext() > 0) {
            // The next batch, until none is left.
        }
    }

    private fun guarded(
        task: String,
        work: () -> Unit,
    ) {
        try {
            work()
        } catch (
            // Neo4j unreachable for a moment, a receiver's DNS failing: log it, and the next round retries.
            @Suppress("TooGenericExceptionCaught") failure: RuntimeException,
        ) {
            LogEvents.changefeedDispatchFailed(task, failure)
        }
    }

    private companion object {
        const val DISPATCH = "dispatch"
        const val STREAMS = "streams"
        const val DERIVE = "derive"

        /** One thread for each task: dispatch, streams and derivation. */
        const val TASKS = 3
    }
}
