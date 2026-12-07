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
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.ChangeLog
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
 * `changefeed.dispatch-interval`, and the streams every `changefeed.poll-interval`, each on a thread
 * of its own, so a slow receiver delays neither the streams nor the connectors' schedules. A round
 * that fails is logged; the next one is the retry.
 */
@Component
class ChangeFeedScheduler(
    private val dispatcher: SubscriptionDispatcher,
    private val streams: ChangeStreams,
    private val log: ChangeLog,
    private val metrics: ChangeFeedMetrics,
    private val properties: ChangeFeedProperties,
) : DisposableBean {
    private val scheduler =
        ThreadPoolTaskScheduler().apply {
            poolSize = 2
            setThreadNamePrefix("changefeed-")
            setWaitForTasksToCompleteOnShutdown(false)
        }

    @EventListener(ApplicationReadyEvent::class)
    fun schedule() {
        metrics.watchSequence { log.head().latestSequence }
        scheduler.initialize()
        scheduler.scheduleWithFixedDelay({ guarded(DISPATCH) { dispatcher.dispatch() } }, properties.dispatchInterval)
        scheduler.scheduleWithFixedDelay({ guarded(STREAMS) { streams.tick() } }, properties.pollInterval)
    }

    override fun destroy() = scheduler.shutdown()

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
    }
}
