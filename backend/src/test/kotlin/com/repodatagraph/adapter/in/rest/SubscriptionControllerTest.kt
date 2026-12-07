package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.InvalidSubscriptionException
import com.repodatagraph.domain.exception.SubscriptionNotFoundException
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.CreatedSubscription
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.DeliveryStatus
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.model.SubscriptionDraft
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.SubscriptionUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * Outbound webhook subscriptions over HTTP (#76, FR5): create one and be shown its secret once, list
 * one's own, remove one, and read its recent delivery attempts - and the refusal of each, a 400
 * naming what is wrong with a subscription and a 404 for one that is not the caller's to see.
 */
@WebMvcTest(SubscriptionController::class)
class SubscriptionControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var subscriptions: SubscriptionUseCase

    @MockitoBean
    private lateinit var subjects: CurrentSubject

    private val ops = Subject("ops", SubjectKind.USER, roles = listOf("operator"))
    private val createdAt = Instant.parse("2026-12-01T09:00:00Z")

    private val hook =
        Subscription(
            id = "6f1c3a52-6c55-4cf4-9b8b-2b3a1c9e8d10",
            name = "ops-hook",
            url = "https://hooks.example.com/sdlc",
            filters = ChangeFilters(types = setOf("Repository"), keyPrefix = "github.com/acme/"),
            enabled = true,
            owner = ops,
            createdAt = createdAt,
            lastDeliveredSequence = 12,
        )

    @BeforeEach
    fun subject() {
        whenever(subjects.current()).thenReturn(ops)
    }

    private fun create(body: String) = post("/api/v1/subscriptions").contentType(MediaType.APPLICATION_JSON).content(body)

    @Test
    fun `POST creates a subscription and shows its secret this once`() {
        val draft =
            SubscriptionDraft(
                name = "ops-hook",
                url = "https://hooks.example.com/sdlc",
                filters = ChangeFilters(types = setOf("Repository"), keyPrefix = "github.com/acme/"),
            )
        whenever(subscriptions.create(ops, draft)).thenReturn(CreatedSubscription(hook, "s3cr3t-shown-once"))

        mockMvc
            .perform(
                create(
                    """{"name":"ops-hook","url":"https://hooks.example.com/sdlc",""" +
                        """"filters":{"types":["Repository"],"keyPrefix":"github.com/acme/"}}""",
                ),
            ).andExpect(status().isCreated)
            .andExpect(header().string("Location", "/api/v1/subscriptions/${hook.id}"))
            .andExpect(jsonPath("$.id").value(hook.id))
            .andExpect(jsonPath("$.secret").value("s3cr3t-shown-once"))
            .andExpect(jsonPath("$.name").value("ops-hook"))
            .andExpect(jsonPath("$.url").value("https://hooks.example.com/sdlc"))
            .andExpect(jsonPath("$.filters.types[0]").value("Repository"))
            .andExpect(jsonPath("$.filters.keyPrefix").value("github.com/acme/"))
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.createdBy").value("ops"))
            .andExpect(jsonPath("$.createdAt").value("2026-12-01T09:00:00Z"))
            .andExpect(jsonPath("$.lastDeliveredSequence").value(12))
            .andExpect(jsonPath("$.failures").value(0))
            .andExpect(jsonPath("$.deadLetteredAt").doesNotExist())
    }

    @Test
    fun `a subscription may follow only some event kinds, in some environment tiers (#89)`() {
        val filters = ChangeFilters(ops = setOf("work_item.live"), environmentTiers = setOf("production"))
        val draft = SubscriptionDraft(name = "lifecycle", url = "https://hooks.example.com/sdlc", filters = filters)
        whenever(subscriptions.create(ops, draft)).thenReturn(CreatedSubscription(hook.copy(filters = filters), "s3cr3t"))

        mockMvc
            .perform(
                create(
                    """{"name":"lifecycle","url":"https://hooks.example.com/sdlc",""" +
                        """"filters":{"ops":["work_item.live"],"environmentTiers":["production"]}}""",
                ),
            ).andExpect(status().isCreated)
            .andExpect(jsonPath("$.filters.ops[0]").value("work_item.live"))
            .andExpect(jsonPath("$.filters.environmentTiers[0]").value("production"))
            .andExpect(jsonPath("$.filters.types").doesNotExist())
    }

    @Test
    fun `a subscription the rules refuse is a 400 naming each problem`() {
        whenever(subscriptions.create(eq(ops), any()))
            .thenThrow(InvalidSubscriptionException(listOf("url must use https", "unknown node type Repo")))

        mockMvc
            .perform(create("""{"name":"bad","url":"http://hooks.example.com","filters":{"types":["Repo"]}}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("invalid subscription"))
            .andExpect(jsonPath("$.details[0]").value("url must use https"))
            .andExpect(jsonPath("$.details[1]").value("unknown node type Repo"))
    }

    @Test
    fun `a subscription without a url is refused before it reaches the rules`() {
        mockMvc
            .perform(create("""{"name":"no-url"}"""))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET lists the caller's subscriptions, never with a secret`() {
        whenever(subscriptions.list(ops)).thenReturn(listOf(hook.copy(failures = 2, deadLetteredAt = createdAt, enabled = false)))

        mockMvc
            .perform(get("/api/v1/subscriptions"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(hook.id))
            .andExpect(jsonPath("$.items[0].secret").doesNotExist())
            .andExpect(jsonPath("$.items[0].enabled").value(false))
            .andExpect(jsonPath("$.items[0].failures").value(2))
            .andExpect(jsonPath("$.items[0].deadLetteredAt").value("2026-12-01T09:00:00Z"))
    }

    @Test
    fun `DELETE removes a subscription`() {
        mockMvc.perform(delete("/api/v1/subscriptions/${hook.id}")).andExpect(status().isNoContent)

        verify(subscriptions).delete(ops, hook.id)
    }

    @Test
    fun `a subscription that is not the caller's to see is not found`() {
        whenever(subscriptions.delete(ops, "someone-elses")).thenThrow(SubscriptionNotFoundException("someone-elses"))

        mockMvc
            .perform(delete("/api/v1/subscriptions/someone-elses"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("subscription not found"))
            .andExpect(jsonPath("$.id").value("someone-elses"))
    }

    @Test
    fun `the deliveries are the recent attempts, newest first`() {
        val attempts =
            listOf(
                DeliveryAttempt("d-2", 13, 14, Instant.parse("2026-12-01T09:05:00Z"), DeliveryStatus.DELIVERED, 200, null),
                DeliveryAttempt(
                    "d-1",
                    13,
                    13,
                    Instant.parse("2026-12-01T09:04:55Z"),
                    DeliveryStatus.FAILED,
                    500,
                    "the receiver answered 500",
                ),
            )
        whenever(subscriptions.deliveries(ops, hook.id, 10)).thenReturn(attempts)

        mockMvc
            .perform(get("/api/v1/subscriptions/${hook.id}/deliveries?limit=10"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].deliveryId").value("d-2"))
            .andExpect(jsonPath("$.items[0].sequence").value(14))
            .andExpect(jsonPath("$.items[0].sequenceRange").value("13-14"))
            .andExpect(jsonPath("$.items[0].attemptedAt").value("2026-12-01T09:05:00Z"))
            .andExpect(jsonPath("$.items[0].status").value("delivered"))
            .andExpect(jsonPath("$.items[0].responseCode").value(200))
            .andExpect(jsonPath("$.items[0].error").doesNotExist())
            .andExpect(jsonPath("$.items[1].status").value("failed"))
            .andExpect(jsonPath("$.items[1].error").value("the receiver answered 500"))
    }

    @Test
    fun `a deliveries limit outside 1 to 100 is refused`() {
        mockMvc
            .perform(get("/api/v1/subscriptions/${hook.id}/deliveries?limit=101"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("limit"))
    }
}
