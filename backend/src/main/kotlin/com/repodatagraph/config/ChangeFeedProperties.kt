package com.repodatagraph.config

import com.repodatagraph.application.changefeed.ChangeFeedSettings
import com.repodatagraph.application.changefeed.WorkItemLifecycleService
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * `changefeed`: the graph's change feed (#76, ADR-0023). See [ChangeFeedSettings] for what each
 * setting does; these add how often the background work runs.
 *
 * @param dispatchInterval how often the webhook dispatcher looks for work
 * @param pollInterval how often the streams look for new events
 * @param deliveryTimeout how long a receiver has to answer a batch
 * @param connectTimeout how long connecting to a receiver may take
 * @param deriveInterval how often the work item lifecycle events (#89) are derived from the log
 * @param deriveBatchSize how many events of the log one round of derivation reads at most
 */
@ConfigurationProperties(prefix = "changefeed")
data class ChangeFeedProperties(
    val retention: Duration = Duration.ofDays(ChangeFeedSettings.DEFAULT_RETENTION_DAYS),
    val excludeTypes: Set<String> = ChangeFeedSettings.DEFAULT_EXCLUDED_TYPES,
    val maxScan: Int = ChangeFeedSettings.DEFAULT_MAX_SCAN,
    val batchSize: Int = ChangeFeedSettings.DEFAULT_BATCH_SIZE,
    val maxAttempts: Int = ChangeFeedSettings.DEFAULT_MAX_ATTEMPTS,
    val backoff: List<Duration> = ChangeFeedSettings.DEFAULT_BACKOFF,
    val heartbeat: Duration = Duration.ofSeconds(ChangeFeedSettings.DEFAULT_HEARTBEAT_SECONDS),
    val maxStreamDuration: Duration = Duration.ofHours(1),
    val maxLag: Long = ChangeFeedSettings.DEFAULT_MAX_LAG,
    val allowPrivateTargets: Boolean = false,
    val allowInsecureTargets: Boolean = false,
    val neighbourhoodLimit: Int = ChangeFeedSettings.DEFAULT_NEIGHBOURHOOD_LIMIT,
    val dispatchInterval: Duration = Duration.ofSeconds(DEFAULT_DISPATCH_SECONDS),
    val pollInterval: Duration = Duration.ofSeconds(1),
    val deliveryTimeout: Duration = Duration.ofSeconds(DEFAULT_DELIVERY_TIMEOUT_SECONDS),
    val connectTimeout: Duration = Duration.ofSeconds(DEFAULT_CONNECT_TIMEOUT_SECONDS),
    val deriveInterval: Duration = Duration.ofSeconds(1),
    val deriveBatchSize: Int = WorkItemLifecycleService.DEFAULT_BATCH_SIZE,
) {
    fun settings() =
        ChangeFeedSettings(
            retention = retention,
            excludedTypes = excludeTypes,
            maxScan = maxScan,
            batchSize = batchSize,
            maxAttempts = maxAttempts,
            backoff = backoff,
            heartbeat = heartbeat,
            maxStreamDuration = maxStreamDuration,
            maxLag = maxLag,
            allowPrivateTargets = allowPrivateTargets,
            allowInsecureTargets = allowInsecureTargets,
            neighbourhoodLimit = neighbourhoodLimit,
        )

    private companion object {
        const val DEFAULT_DISPATCH_SECONDS = 5L
        const val DEFAULT_DELIVERY_TIMEOUT_SECONDS = 10L
        const val DEFAULT_CONNECT_TIMEOUT_SECONDS = 5L
    }
}
