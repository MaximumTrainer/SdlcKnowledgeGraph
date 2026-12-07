package com.repodatagraph.adapter.`in`.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * How many results the policy withheld from one request (#31 FR4): counted on the request as the
 * filter runs, so the agent query API can say what was cut without asking the policy again.
 */
class PolicyTallyTest {
    @Test
    fun `what the policy withholds is counted on the request`() {
        val request = MockHttpServletRequest()
        RequestContextHolder.setRequestAttributes(ServletRequestAttributes(request))
        try {
            PolicyTally.add(2)
            PolicyTally.add(0)
            PolicyTally.add(1)

            assertEquals(3, PolicyTally.of(request))
        } finally {
            RequestContextHolder.resetRequestAttributes()
        }
    }

    @Test
    fun `outside a request nothing is counted, and nothing fails`() {
        PolicyTally.add(5)

        assertEquals(0, PolicyTally.of(MockHttpServletRequest()))
    }
}
