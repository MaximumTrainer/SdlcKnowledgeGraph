package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.application.freshness.FactFreshness
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.`in`.NodeLookupUseCase
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * Finding a node without knowing its key (#97 FR-2, #31 FR7): resolving an identifier in any form a
 * system writes it, and searching by part of a name. Both answer the node shapes the node API does,
 * so the policy filters them the same way.
 */
@WebMvcTest(NodeLookupController::class)
@Import(NodeRestExceptionHandler::class, RestExceptionHandler::class)
class NodeLookupControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var lookup: NodeLookupUseCase

    @MockitoBean
    @Suppress("UnusedPrivateProperty")
    private lateinit var factFreshness: FactFreshness

    private val payments =
        GraphNode(
            key = NodeKey("Repository", "github.com/acme/payments"),
            props = mapOf("url" to "https://github.com/acme/payments", "name" to "payments"),
            provenance = Provenance.manual(Instant.parse("2026-01-01T00:00:00Z")),
        )

    @Test
    fun `an identifier resolves to the node it names`() {
        whenever(lookup.resolve("git@github.com:Acme/Payments.git")).thenReturn(payments)

        mockMvc
            .perform(get("/api/v1/resolve").param("identifier", "git@github.com:Acme/Payments.git"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value("Repository:github.com/acme/payments"))
            .andExpect(jsonPath("$.type").value("Repository"))
    }

    @Test
    fun `an identifier that names nothing is a 404 saying so`() {
        mockMvc
            .perform(get("/api/v1/resolve").param("identifier", "nothing-at-all"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("nothing resolves to the identifier"))
    }

    @Test
    fun `a blank identifier is a 400 naming it`() {
        mockMvc
            .perform(get("/api/v1/resolve").param("identifier", " "))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("identifier"))
    }

    @Test
    fun `a search answers a page of nodes, nearest match first`() {
        whenever(lookup.search("pay", "Repository", 5)).thenReturn(listOf(payments))

        mockMvc
            .perform(get("/api/v1/search").param("q", "pay").param("type", "Repository").param("limit", "5"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value("Repository:github.com/acme/payments"))
            .andExpect(jsonPath("$.items.length()").value(1))
    }

    @Test
    fun `a search needs something to look for, and bounds how much it answers`() {
        mockMvc.perform(get("/api/v1/search").param("q", "")).andExpect(status().isBadRequest)
        mockMvc.perform(get("/api/v1/search").param("q", "pay").param("limit", "51")).andExpect(status().isBadRequest)
    }
}
