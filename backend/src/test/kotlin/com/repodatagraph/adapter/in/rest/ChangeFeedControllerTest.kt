package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.DerivedFacts
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * `GET /api/v1/changes` (#76, FR2, FR3): the query the parameters make, the page's shape, and the
 * refusals - a parameter out of bounds is a 400 naming it, and a cursor older than the log a 410
 * saying where the log now begins, so a client resyncs rather than silently missing events.
 */
@WebMvcTest(ChangeFeedController::class)
class ChangeFeedControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var feed: ChangeFeedUseCase

    @MockitoBean
    private lateinit var subjects: CurrentSubject

    private val copilot = Subject("copilot", SubjectKind.AGENT, roles = listOf("agent-reader"))
    private val at = Instant.parse("2026-12-01T10:00:00Z")

    private val owned =
        ChangeEvent(
            sequence = 3,
            occurredAt = at,
            op = ChangeOp.EDGE_CREATED,
            targetType = "Repository",
            targetKey = "github.com/acme/payments",
            edge = ChangedEdge("OWNED_BY", "Repository:github.com/acme/payments", "Team:platform"),
            changedProperties = emptyList(),
            subjectId = "dan",
            subjectKind = "user",
            sourceSystem = "manual",
        )

    @BeforeEach
    fun subject() {
        whenever(subjects.current()).thenReturn(copilot)
    }

    @Test
    fun `the parameters become the query, asked as the caller`() {
        val query =
            ChangeQuery(
                cursor = 2,
                since = null,
                limit = 50,
                filters =
                    ChangeFilters(
                        types = setOf("Repository", "Service"),
                        edgeTypes = setOf("DEPENDS_ON"),
                        keyPrefix = "github.com/acme/",
                    ),
            )
        whenever(
            feed.page(copilot, query),
        ).thenReturn(ChangePage(listOf(owned), nextCursor = 3, latestSequence = 9, oldestSequence = 1, truncatedByPolicy = 2))

        mockMvc
            .perform(get("/api/v1/changes?cursor=2&limit=50&types=Repository,Service&edgeTypes=DEPENDS_ON&keyPrefix=github.com/acme/"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].sequence").value(3))
            .andExpect(jsonPath("$.items[0].occurredAt").value("2026-12-01T10:00:00Z"))
            .andExpect(jsonPath("$.items[0].op").value("edge.created"))
            .andExpect(jsonPath("$.items[0].targetType").value("Repository"))
            .andExpect(jsonPath("$.items[0].targetKey").value("github.com/acme/payments"))
            .andExpect(jsonPath("$.items[0].edge.type").value("OWNED_BY"))
            .andExpect(jsonPath("$.items[0].edge.fromId").value("Repository:github.com/acme/payments"))
            .andExpect(jsonPath("$.items[0].edge.toId").value("Team:platform"))
            .andExpect(jsonPath("$.items[0].changedProperties.length()").value(0))
            .andExpect(jsonPath("$.items[0].subjectId").value("dan"))
            .andExpect(jsonPath("$.items[0].subjectKind").value("user"))
            .andExpect(jsonPath("$.items[0].sourceSystem").value("manual"))
            .andExpect(jsonPath("$.items[0].syncRunId").doesNotExist())
            .andExpect(jsonPath("$.items[0].filterTruncated").doesNotExist())
            .andExpect(jsonPath("$.nextCursor").value(3))
            .andExpect(jsonPath("$.latestSequence").value(9))
            .andExpect(jsonPath("$.oldestSequence").value(1))
            .andExpect(jsonPath("$.truncatedByPolicy").value(2))
    }

    @Test
    fun `without a cursor the page starts where since says, and the limit defaults to 100`() {
        val since = Instant.parse("2026-11-30T00:00:00Z")
        whenever(feed.page(copilot, ChangeQuery(cursor = null, since = since, limit = 100)))
            .thenReturn(ChangePage(emptyList(), nextCursor = 9, latestSequence = 9, oldestSequence = 1, truncatedByPolicy = 0))

        mockMvc
            .perform(get("/api/v1/changes?since=2026-11-30T00:00:00Z"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(0))
            .andExpect(jsonPath("$.nextCursor").value(9))
    }

    @Test
    fun `a node's neighbourhood narrows the page`() {
        val query = ChangeQuery(limit = 100, filters = ChangeFilters(nodeId = "Service:payments-api", depth = 2))
        whenever(feed.page(copilot, query))
            .thenReturn(
                ChangePage(
                    listOf(owned.copy(filterTruncated = true)),
                    nextCursor = 3,
                    latestSequence = 3,
                    oldestSequence = 1,
                    truncatedByPolicy = 0,
                ),
            )

        mockMvc
            .perform(get("/api/v1/changes?nodeId=Service:payments-api&depth=2"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].filterTruncated").value(true))
    }

    @Test
    fun `a limit outside 1 to 1000 is refused, naming it`() {
        mockMvc
            .perform(get("/api/v1/changes?limit=1001"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("limit"))
        mockMvc
            .perform(get("/api/v1/changes?limit=0"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("limit"))
        verify(feed, never()).page(any(), any())
    }

    @Test
    fun `a depth needs a node, and goes no further than 2`() {
        mockMvc
            .perform(get("/api/v1/changes?depth=1"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("nodeId"))
        mockMvc
            .perform(get("/api/v1/changes?nodeId=Service:payments-api&depth=3"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("depth"))
    }

    @Test
    fun `a negative cursor is refused`() {
        mockMvc
            .perform(get("/api/v1/changes?cursor=-1"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("cursor"))
    }

    @Test
    fun `a cursor older than the log is 410, saying where the log now begins`() {
        whenever(feed.page(eq(copilot), any())).thenThrow(CursorExpiredException(cursor = 50, oldestSequence = 100))

        mockMvc
            .perform(get("/api/v1/changes?cursor=50"))
            .andExpect(status().isGone)
            .andExpect(content().contentTypeCompatibleWith("application/json"))
            .andExpect(jsonPath("$.error").value("cursor expired"))
            .andExpect(jsonPath("$.oldestSequence").value(100))
    }

    @Test
    fun `event kinds and environment tiers narrow the page (#89)`() {
        val query =
            ChangeQuery(
                limit = 100,
                filters = ChangeFilters(ops = setOf("work_item.live", "deployment.failed"), environmentTiers = setOf("production")),
            )
        whenever(feed.page(copilot, query))
            .thenReturn(ChangePage(listOf(live), nextCursor = 7, latestSequence = 7, oldestSequence = 1, truncatedByPolicy = 0))

        mockMvc
            .perform(get("/api/v1/changes?ops=work_item.live,deployment.failed&environmentTiers=production"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1))
    }

    @Test
    fun `a derived event carries what it is about, and the deployment that caused it (#89)`() {
        whenever(feed.page(eq(copilot), any()))
            .thenReturn(ChangePage(listOf(live), nextCursor = 7, latestSequence = 7, oldestSequence = 1, truncatedByPolicy = 0))

        mockMvc
            .perform(get("/api/v1/changes"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].op").value("work_item.live"))
            .andExpect(jsonPath("$.items[0].targetType").value("ExternalWorkItem"))
            .andExpect(jsonPath("$.items[0].targetKey").value("chorus://task/01JABC"))
            .andExpect(jsonPath("$.items[0].eventId").value(EVENT_ID))
            .andExpect(jsonPath("$.items[0].workItemUri").value("chorus://task/01JABC"))
            .andExpect(jsonPath("$.items[0].changeSha").value("a1b2c3"))
            .andExpect(jsonPath("$.items[0].deploymentId").value(DEPLOYMENT))
            .andExpect(jsonPath("$.items[0].environmentKey").value("production"))
            .andExpect(jsonPath("$.items[0].environmentTier").value("production"))
            .andExpect(jsonPath("$.items[0].status").value("SUCCESS"))
            .andExpect(jsonPath("$.items[0].deployedAt").value("2026-12-01T09:00:00Z"))
            .andExpect(jsonPath("$.items[0].lineage").value("known"))
            .andExpect(jsonPath("$.items[0].sourceSystem").value("github-actions"))
            .andExpect(jsonPath("$.items[0].sourceId").value("https://github.com/acme/payments/actions/runs/7"))
            .andExpect(jsonPath("$.items[0].causedBy").value(5))
            .andExpect(jsonPath("$.items[0].workItems").doesNotExist())
            .andExpect(jsonPath("$.items[0].edge").doesNotExist())
    }

    @Test
    fun `an event kind or a tier the feed does not know is refused, naming it (#89)`() {
        mockMvc
            .perform(get("/api/v1/changes?ops=work_item.shipped"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("ops"))
        mockMvc
            .perform(get("/api/v1/changes?environmentTiers=prod"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("environmentTiers"))
        verify(feed, never()).page(any(), any())
    }

    private val live =
        ChangeEvent(
            sequence = 7,
            occurredAt = at,
            op = ChangeOp.WORK_ITEM_LIVE,
            targetType = "ExternalWorkItem",
            targetKey = "chorus://task/01JABC",
            subjectId = "system",
            subjectKind = "system",
            sourceSystem = "github-actions",
            syncRunId = "run-1",
            derived =
                DerivedFacts(
                    eventId = EVENT_ID,
                    deploymentId = DEPLOYMENT,
                    environmentKey = "production",
                    environmentTier = "production",
                    status = "SUCCESS",
                    deployedAt = Instant.parse("2026-12-01T09:00:00Z"),
                    workItemUri = "chorus://task/01JABC",
                    changeSha = "a1b2c3",
                    lineage = "known",
                    sourceId = "https://github.com/acme/payments/actions/runs/7",
                    causedBy = 5,
                ),
        )

    private companion object {
        const val DEPLOYMENT = "Deployment:acme/payments:1.4.0#production#1789297200"
        const val EVENT_ID = "4f9e8a0c1b2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b"
    }
}
