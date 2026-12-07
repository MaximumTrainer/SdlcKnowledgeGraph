package com.repodatagraph.adapter.`in`.agent

import com.repodatagraph.config.AgentProperties
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * The agent surfaces' rate limit (#31 FR5): a token bucket per caller, holding the burst and refilled
 * at the rate a minute. One instance serves `/graphql/agent` and `/mcp`, so an agent's tool calls and
 * its persisted queries draw on the same bucket.
 *
 * In memory, per instance: the limit protects an instance from one noisy caller, and an instance
 * that restarts forgets nothing that matters. Callers are keyed by subject, the anonymous reader by
 * the address it came from.
 */
class AgentRateLimiter(
    properties: AgentProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val perMinute = properties.rateLimit.requestsPerMinute
    private val burst = properties.rateLimit.burst
    private val enabled = perMinute > 0 && burst > 0
    private val buckets = ConcurrentHashMap<String, Bucket>()

    private class Bucket(
        var tokens: Double,
        var at: Long,
    )

    /** Null when [caller] may go ahead, which takes a token; otherwise how long until it may. */
    fun acquire(caller: String): Duration? {
        if (!enabled) return null
        val now = clock.millis()
        var wait: Duration? = null
        buckets.compute(caller) { _, existing ->
            val bucket = existing ?: Bucket(burst.toDouble(), now)
            val refilled = (now - bucket.at) * perMinute / MILLIS_PER_MINUTE
            bucket.tokens = minOf(burst.toDouble(), bucket.tokens + refilled)
            bucket.at = now
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0
            } else {
                val millis = ((1.0 - bucket.tokens) * MILLIS_PER_MINUTE / perMinute).toLong()
                wait = Duration.ofSeconds(((millis + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND).coerceAtLeast(1))
            }
            bucket
        }
        if (buckets.size > MAX_CALLERS) buckets.entries.removeIf { it.value.tokens >= burst }
        return wait
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000.0
        const val MILLIS_PER_SECOND = 1000L
        const val MAX_CALLERS = 10_000
    }
}
