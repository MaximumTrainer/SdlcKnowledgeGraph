package com.repodatagraph.application.changefeed

import java.time.Duration

/**
 * How the change feed behaves (#76), from `changefeed.*`.
 *
 * @param retention how long an event is kept before the archive trims it (FR10)
 * @param excludedTypes node types whose writes are not logged: the graph's own records, written as a
 *   side effect of every other write, and the change log itself
 * @param maxScan how many events one page may read past to fill itself, so a narrow filter over a long
 *   log answers in bounded time and says where it got to
 * @param batchSize the most events one webhook post carries
 * @param maxAttempts the failed attempts after which a subscription is dead-lettered
 * @param backoff how long to wait after each failure in turn; the last applies to every later one
 * @param heartbeat how long a quiet stream waits before sending a comment, so a proxy keeps it open
 * @param maxStreamDuration how long a stream lasts before the client is asked to reconnect, and
 *   is judged by the policy again
 * @param maxLag how far behind the head a stream client may fall before it is let go
 * @param allowPrivateTargets whether a webhook may point inside the network the API runs in
 * @param allowInsecureTargets whether a webhook may use plain http
 * @param neighbourhoodLimit the most nodes a neighbourhood filter reads per hop
 */
data class ChangeFeedSettings(
    val retention: Duration = Duration.ofDays(DEFAULT_RETENTION_DAYS),
    val excludedTypes: Set<String> = DEFAULT_EXCLUDED_TYPES,
    val maxScan: Int = DEFAULT_MAX_SCAN,
    val batchSize: Int = DEFAULT_BATCH_SIZE,
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    val backoff: List<Duration> = DEFAULT_BACKOFF,
    val heartbeat: Duration = Duration.ofSeconds(DEFAULT_HEARTBEAT_SECONDS),
    val maxStreamDuration: Duration = Duration.ofHours(1),
    val maxLag: Long = DEFAULT_MAX_LAG,
    val allowPrivateTargets: Boolean = false,
    val allowInsecureTargets: Boolean = false,
    val neighbourhoodLimit: Int = DEFAULT_NEIGHBOURHOOD_LIMIT,
) {
    init {
        require(backoff.isNotEmpty()) { "changefeed.backoff needs at least one duration" }
        require(maxAttempts >= 1) { "changefeed.max-attempts must be at least 1" }
        require(batchSize >= 1) { "changefeed.batch-size must be at least 1" }
    }

    /** How long to wait after the [failures]th failure in a row. */
    fun backoffAfter(failures: Int): Duration = backoff[(failures - 1).coerceIn(0, backoff.lastIndex)]

    companion object {
        const val DEFAULT_RETENTION_DAYS = 30L
        const val DEFAULT_MAX_SCAN = 10_000
        const val DEFAULT_BATCH_SIZE = 50
        const val DEFAULT_MAX_ATTEMPTS = 8
        const val DEFAULT_HEARTBEAT_SECONDS = 15L
        const val DEFAULT_MAX_LAG = 10_000L
        const val DEFAULT_NEIGHBOURHOOD_LIMIT = 5000

        val DEFAULT_EXCLUDED_TYPES =
            setOf(
                "SyncRun",
                "AuditEvent",
                "EvalRun",
                "ChangeEvent",
                "Subscription",
                "NodeVersion",
                "OntologyMigration",
                "ConnectorState",
            )

        val DEFAULT_BACKOFF: List<Duration> =
            listOf(
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofMinutes(2),
                Duration.ofMinutes(10),
                Duration.ofHours(1),
            )
    }
}
