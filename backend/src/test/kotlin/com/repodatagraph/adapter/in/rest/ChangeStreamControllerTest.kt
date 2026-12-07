package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.out.CurrentSubject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/**
 * `GET /api/v1/changes/stream` (#76, FR4): where a stream starts - after `Last-Event-ID` when the
 * client reconnects, else after `cursor` - with the same filters as a page, opened as the caller; and
 * a cursor older than the log refused with the 410 a page gets, before any stream is opened.
 */
@WebMvcTest(ChangeStreamController::class)
class ChangeStreamControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var streams: ChangeStreams

    @MockitoBean
    private lateinit var subjects: CurrentSubject

    private val copilot = Subject("copilot", SubjectKind.AGENT, roles = listOf("agent-reader"))

    @BeforeEach
    fun subject() {
        whenever(subjects.current()).thenReturn(copilot)
        whenever(streams.open(any(), any())).thenReturn(SseEmitter())
    }

    @Test
    fun `a reconnecting client resumes after its Last-Event-ID, which wins over the cursor`() {
        mockMvc
            .perform(get("/api/v1/changes/stream?cursor=1&types=Repository").header("Last-Event-ID", "4"))
            .andExpect(request().asyncStarted())

        verify(streams).open(copilot, ChangeQuery(cursor = 4, filters = ChangeFilters(types = setOf("Repository"))))
    }

    @Test
    fun `a new client starts after its cursor, filtered as a page is`() {
        mockMvc
            .perform(get("/api/v1/changes/stream?cursor=7&edgeTypes=DEPENDS_ON&keyPrefix=github.com/acme/&nodeId=Service:api&depth=1"))
            .andExpect(request().asyncStarted())

        val filters = ChangeFilters(edgeTypes = setOf("DEPENDS_ON"), keyPrefix = "github.com/acme/", nodeId = "Service:api", depth = 1)
        verify(streams).open(copilot, ChangeQuery(cursor = 7, filters = filters))
    }

    @Test
    fun `a client with neither starts at the head of the log`() {
        mockMvc.perform(get("/api/v1/changes/stream")).andExpect(request().asyncStarted())

        verify(streams).open(copilot, ChangeQuery())
    }

    @Test
    fun `a Last-Event-ID that is not a sequence is refused`() {
        mockMvc
            .perform(get("/api/v1/changes/stream").header("Last-Event-ID", "abc"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("Last-Event-ID"))
    }

    @Test
    fun `a cursor older than the log is 410 before a stream opens`() {
        whenever(streams.open(eq(copilot), any())).thenThrow(CursorExpiredException(cursor = 2, oldestSequence = 40))

        mockMvc
            .perform(get("/api/v1/changes/stream?cursor=2"))
            .andExpect(status().isGone)
            .andExpect(jsonPath("$.error").value("cursor expired"))
            .andExpect(jsonPath("$.oldestSequence").value(40))
    }
}
