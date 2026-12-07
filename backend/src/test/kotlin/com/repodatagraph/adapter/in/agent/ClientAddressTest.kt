package com.repodatagraph.adapter.`in`.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest

/** The anonymous reader's address behind the web interface's proxy (#31 FR5). */
class ClientAddressTest {
    @Test
    fun `behind the proxy, the address the proxy appended is the client's`() {
        val request =
            MockHttpServletRequest().apply {
                remoteAddr = "10.0.0.2"
                addHeader("X-Forwarded-For", "6.6.6.6, 203.0.113.7")
            }

        assertEquals("203.0.113.7", ClientAddress.of(request))
    }

    @Test
    fun `without a proxy, the connection's own address`() {
        assertEquals("10.0.0.2", ClientAddress.of(MockHttpServletRequest().apply { remoteAddr = "10.0.0.2" }))
    }
}
