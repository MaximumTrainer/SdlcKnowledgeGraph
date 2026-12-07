package com.repodatagraph.application.changefeed

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.DeliveryStatus
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.SubscriptionStore
import com.repodatagraph.domain.port.out.WebhookResponse
import com.repodatagraph.domain.port.out.WebhookSender
import com.repodatagraph.observability.ChangeFeedMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Delivering the change feed to webhooks (#76, FR6): batches signed and posted from the
 * subscription's cursor, the cursor moved only by a 2xx, every other answer retried on the backoff
 * schedule and dead-lettered after the last attempt, and each batch read as the subscription's owner,
 * so an owner who may no longer see something no longer receives it.
 */
class SubscriptionDispatcherTest {
    private val start = Instant.parse("2026-12-01T10:00:00Z")
    private val clock = MovableClock(start)
    private val ops = Subject("ops", SubjectKind.USER, roles = listOf("operator"))
    private val mapper = jacksonObjectMapper()
    private val meters = SimpleMeterRegistry()
    private val settings = ChangeFeedSettings(batchSize = 50, maxAttempts = 3, allowPrivateTargets = false, allowInsecureTargets = false)

    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId?): Clock = this

        override fun instant(): Instant = now
    }

    private val events = mutableListOf<ChangeEvent>()

    private fun event(
        sequence: Long,
        key: String = "github.com/acme/r$sequence",
    ) = ChangeEvent(
        sequence,
        start.plusSeconds(sequence),
        ChangeOp.NODE_CREATED,
        "Repository",
        key,
        changedProperties = listOf("url"),
        subjectId = "dan",
        subjectKind = "user",
        sourceSystem = "manual",
    )

    /** The feed as a list, read by whoever asks and recording who that was. */
    private inner class ListFeed : ChangeFeedUseCase {
        val askedAs = mutableListOf<Subject>()
        var expired = false

        override fun head() = ChangeLogHead(events.maxOfOrNull { it.sequence } ?: 0, 1)

        override fun page(
            subject: Subject,
            query: ChangeQuery,
        ): ChangePage {
            askedAs += subject
            if (expired) throw CursorExpiredException(query.cursor ?: 0, 100)
            val after = events.filter { it.sequence > (query.cursor ?: 0) }.take(query.limit)
            val kept = after.filter { query.filters.matches(it) }
            return ChangePage(kept, after.lastOrNull()?.sequence ?: (query.cursor ?: 0), head().latestSequence, 1, 0)
        }

        override fun resume(query: ChangeQuery): Long = query.cursor ?: head().latestSequence
    }

    private inner class Log : ChangeLog {
        override fun head() = ChangeLogHead(events.maxOfOrNull { it.sequence } ?: 0, 1)

        override fun after(
            sequence: Long,
            limit: Int,
        ) = events.filter { it.sequence > sequence }.take(limit)

        override fun firstAtOrAfter(instant: Instant): Long? = null

        override fun trim(before: Instant): Long = 0
    }

    private class MemoryStore : SubscriptionStore {
        val subscriptions = linkedMapOf<String, Subscription>()
        val secrets = mutableMapOf<String, String>()
        val attempts = mutableMapOf<String, MutableList<DeliveryAttempt>>()

        override fun create(
            subscription: Subscription,
            secret: String,
        ) {
            subscriptions[subscription.id] = subscription
            secrets[subscription.id] = secret
        }

        override fun find(id: String) = subscriptions[id]

        override fun all() = subscriptions.values.toList()

        override fun delete(id: String) = subscriptions.remove(id) != null

        override fun secret(id: String) = secrets[id]

        override fun save(subscription: Subscription) {
            subscriptions[subscription.id] = subscription
        }

        override fun recordAttempt(
            id: String,
            attempt: DeliveryAttempt,
        ) {
            attempts.getOrPut(id) { mutableListOf() }.add(0, attempt)
        }

        override fun attempts(
            id: String,
            limit: Int,
        ) = attempts[id].orEmpty().take(limit)
    }

    private class Post(
        val url: String,
        val body: ByteArray,
        val headers: Map<String, String>,
    )

    private class Receiver : WebhookSender {
        val posts = mutableListOf<Post>()
        val answers = ArrayDeque<WebhookResponse>()

        override fun post(
            url: String,
            body: ByteArray,
            headers: Map<String, String>,
        ): WebhookResponse {
            posts += Post(url, body, headers)
            return answers.removeFirstOrNull() ?: WebhookResponse(200, null)
        }
    }

    private val store = MemoryStore()
    private val feed = ListFeed()
    private val receiver = Receiver()
    private var ownerStanding = true
    private var resolved = listOf(InetAddress.getByName("93.184.216.34"))
    private val validator = WebhookTargetValidator(settings) { resolved }

    private val dispatcher =
        SubscriptionDispatcher(
            store = store,
            feed = feed,
            log = Log(),
            sender = receiver,
            validator = validator,
            standing = { ownerStanding },
            settings = settings,
            metrics = ChangeFeedMetrics(meters),
            objectMapper = mapper,
            clock = clock,
        )

    private val hook =
        Subscription(
            id = "sub-1",
            name = "ops-hook",
            url = "https://hooks.example.com/sdlc",
            filters = ChangeFilters(types = setOf("Repository")),
            enabled = true,
            owner = ops,
            createdAt = start,
            lastDeliveredSequence = 0,
        )

    private fun subscribed(subscription: Subscription = hook) = store.create(subscription, "s3cr3t")

    private fun current() = store.find(hook.id)!!

    private fun hmac(body: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("s3cr3t".toByteArray(), "HmacSHA256"))
        return mac.doFinal(body).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `a batch is posted signed, named by its range and an idempotency key, and moves the cursor`() {
        subscribed()
        events += event(1)
        events += event(2)

        dispatcher.dispatch()

        val post = receiver.posts.single()
        assertEquals(hook.url, post.url)
        assertEquals("sha256=" + hmac(post.body), post.headers["X-Sdlc-Signature"])
        assertEquals("1-2", post.headers["X-Sdlc-Sequence-Range"])
        assertEquals("application/json", post.headers["Content-Type"])
        assertTrue(post.headers["X-Sdlc-Delivery-Id"].orEmpty().matches(UUID))
        val body = mapper.readTree(post.body)
        assertEquals("sub-1", body.path("subscriptionId").asText())
        assertEquals(listOf(1L, 2L), body.path("events").map { it.path("sequence").asLong() })
        assertEquals("node.created", body.path("events")[0].path("op").asText())
        assertEquals("2026-12-01T10:00:01Z", body.path("events")[0].path("occurredAt").asText())
        assertEquals(2, current().lastDeliveredSequence)
        assertEquals(0, current().failures)
        val attempt = store.attempts(hook.id, 10).single()
        assertEquals(DeliveryStatus.DELIVERED, attempt.status)
        assertEquals(200, attempt.responseCode)
        assertEquals(1, attempt.firstSequence)
        assertEquals(2, attempt.lastSequence)
        assertEquals(1.0, meters.counter("sdlc.changefeed.deliveries", "outcome", "delivered").count())
    }

    @Test
    fun `a backlog goes out in batches of at most the batch size`() {
        subscribed()
        events += (1L..120).map { event(it) }

        dispatcher.dispatch()

        assertEquals(listOf(50, 50, 20), receiver.posts.map { mapper.readTree(it.body).path("events").size() })
        assertEquals(120, current().lastDeliveredSequence)
    }

    @Test
    fun `events the filters leave out are skipped without a post, and the cursor still moves`() {
        subscribed(hook.copy(filters = ChangeFilters(types = setOf("Team"))))
        events += event(1)

        dispatcher.dispatch()

        assertEquals(0, receiver.posts.size)
        assertEquals(1, current().lastDeliveredSequence)
    }

    @Test
    fun `a failure is recorded and retried on the backoff schedule, with the same idempotency key`() {
        subscribed()
        events += event(1)
        receiver.answers += WebhookResponse(500, null)

        dispatcher.dispatch()

        assertEquals(1, current().failures)
        assertEquals(0, current().lastDeliveredSequence)
        assertEquals(start.plus(Duration.ofSeconds(5)), current().nextAttemptAt)
        val failed = store.attempts(hook.id, 10).single()
        assertEquals(DeliveryStatus.FAILED, failed.status)
        assertEquals(500, failed.responseCode)
        assertEquals("the receiver answered 500", failed.error)

        clock.now = start.plusSeconds(4)
        dispatcher.dispatch()
        assertEquals(1, receiver.posts.size, "not retried before its backoff")

        clock.now = start.plusSeconds(5)
        dispatcher.dispatch()
        assertEquals(2, receiver.posts.size)
        assertEquals(receiver.posts[0].headers["X-Sdlc-Delivery-Id"], receiver.posts[1].headers["X-Sdlc-Delivery-Id"])
        assertEquals(1, current().lastDeliveredSequence)
        assertEquals(0, current().failures)
        assertNull(current().nextAttemptAt)
        assertEquals(listOf(DeliveryStatus.DELIVERED, DeliveryStatus.FAILED), store.attempts(hook.id, 10).map { it.status })
    }

    @Test
    fun `the backoff grows from five seconds to an hour, then stays at an hour`() {
        val schedule = ChangeFeedSettings().backoff

        assertEquals(
            listOf(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofHours(1)),
            schedule,
        )
        assertEquals(Duration.ofHours(1), ChangeFeedSettings().backoffAfter(7))
        assertEquals(Duration.ofSeconds(5), ChangeFeedSettings().backoffAfter(1))
    }

    @Test
    fun `after the last attempt the subscription is dead-lettered and disabled`() {
        subscribed()
        events += event(1)
        repeat(3) { receiver.answers += WebhookResponse(503, null) }

        repeat(3) {
            dispatcher.dispatch()
            clock.now = clock.now.plus(Duration.ofHours(2))
        }

        assertEquals(3, receiver.posts.size)
        assertFalse(current().enabled)
        assertEquals(start.plus(Duration.ofHours(4)), current().deadLetteredAt)
        assertEquals(1.0, meters.counter("sdlc.changefeed.deadletters").count())

        dispatcher.dispatch()
        assertEquals(3, receiver.posts.size, "a dead-lettered subscription is not delivered to")
    }

    @Test
    fun `a receiver that cannot be reached is a failure naming why`() {
        subscribed()
        events += event(1)
        receiver.answers += WebhookResponse(null, "connection refused")

        dispatcher.dispatch()

        val failed = store.attempts(hook.id, 10).single()
        assertEquals(DeliveryStatus.FAILED, failed.status)
        assertNull(failed.responseCode)
        assertEquals("connection refused", failed.error)
    }

    @Test
    fun `a target that now resolves to a private address is not posted to`() {
        subscribed()
        events += event(1)
        resolved = listOf(InetAddress.getByName("10.0.0.7"))

        dispatcher.dispatch()

        assertEquals(0, receiver.posts.size)
        assertTrue(
            store
                .attempts(hook.id, 10)
                .single()
                .error
                .orEmpty()
                .contains("private"),
        )
    }

    @Test
    fun `each batch is read as the subscription's owner`() {
        subscribed()
        events += event(1)

        dispatcher.dispatch()

        assertEquals(listOf(ops), feed.askedAs.distinct())
    }

    @Test
    fun `an owner no longer registered stops receiving, and the subscription is disabled`() {
        subscribed()
        events += event(1)
        ownerStanding = false

        dispatcher.dispatch()

        assertEquals(0, receiver.posts.size)
        assertFalse(current().enabled)
    }

    @Test
    fun `a subscription left behind the log is dead-lettered, since it can no longer catch up`() {
        subscribed()
        events += event(1)
        feed.expired = true

        dispatcher.dispatch()

        assertFalse(current().enabled)
        assertEquals(start, current().deadLetteredAt)
        assertTrue(
            store
                .attempts(hook.id, 10)
                .single()
                .error
                .orEmpty()
                .contains("cursor expired"),
        )
    }

    @Test
    fun `the lag is how long the oldest undelivered event has waited`() {
        subscribed()
        events += event(1)
        receiver.answers += WebhookResponse(500, null)
        clock.now = start.plusSeconds(61)

        dispatcher.dispatch()

        assertEquals(60.0, meters.get("sdlc.changefeed.lag.seconds").gauge().value())
    }

    private companion object {
        val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
