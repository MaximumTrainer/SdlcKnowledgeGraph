package com.repodatagraph.adapter.`in`.agent

import com.repodatagraph.config.AgentProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The agent query API's rate limit (#31 FR5): a bucket per caller that holds the burst and refills at
 * the rate a minute, and a refusal that says how long until the next request would be let through.
 */
class AgentRateLimiterTest {
    private var now = Instant.parse("2026-09-01T00:00:00Z")
    private val clock =
        object : Clock() {
            override fun getZone() = ZoneOffset.UTC

            override fun withZone(zone: java.time.ZoneId?) = this

            override fun instant() = now
        }
    private val limiter = AgentRateLimiter(AgentProperties(rateLimit = AgentProperties.RateLimit(requestsPerMinute = 60, burst = 2)), clock)

    @Test
    fun `a caller may send its burst, then waits for the bucket to refill`() {
        assertNull(limiter.acquire("copilot"))
        assertNull(limiter.acquire("copilot"))

        val wait = limiter.acquire("copilot")
        assertEquals(Duration.ofSeconds(1), wait)

        now = now.plusSeconds(1)
        assertNull(limiter.acquire("copilot"))
    }

    @Test
    fun `each caller has a bucket of its own`() {
        repeat(2) { limiter.acquire("copilot") }

        assertNull(limiter.acquire("reviewer"))
    }

    @Test
    fun `a limit of zero turns the limiter off`() {
        val off = AgentRateLimiter(AgentProperties(rateLimit = AgentProperties.RateLimit(requestsPerMinute = 0, burst = 0)), clock)

        assertTrue((1..1000).all { off.acquire("copilot") == null })
    }
}
