package com.repodatagraph.application.changefeed

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.model.ChangePage
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.DeliveryStatus
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.port.`in`.ChangeFeedUseCase
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.SubjectStanding
import com.repodatagraph.domain.port.out.SubscriptionStore
import com.repodatagraph.domain.port.out.WebhookSender
import com.repodatagraph.observability.ChangeFeedMetrics
import com.repodatagraph.observability.LogEvents
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Delivers the change feed to webhooks (#76, FR6), one subscription at a time, each until it has
 * caught up or a batch fails.
 *
 * A batch is the next page of the feed after the subscription's cursor, read as its owner - so an
 * owner who may no longer see something no longer receives it - filtered by its filters, at most
 * [ChangeFeedSettings.batchSize] events. It is posted signed with the subscription's secret
 * (`X-Sdlc-Signature: sha256=<hex HMAC of the body>`), named by its range (`X-Sdlc-Sequence-Range`)
 * and by an idempotency key that is the same on every attempt at the same range
 * (`X-Sdlc-Delivery-Id`). Only a 2xx moves the cursor. Anything else is retried on the backoff
 * schedule, and after [ChangeFeedSettings.maxAttempts] failures in a row the subscription is
 * dead-lettered: disabled, with when it was given up on.
 *
 * Delivery is at least once: a receiver that answered 2xx too late to be heard is sent the batch
 * again, under the same delivery id.
 */
@Suppress("LongParameterList") // Each is a port or a setting the dispatcher needs; none is optional.
class SubscriptionDispatcher(
    private val store: SubscriptionStore,
    private val feed: ChangeFeedUseCase,
    private val log: ChangeLog,
    private val sender: WebhookSender,
    private val validator: WebhookTargetValidator,
    private val standing: SubjectStanding,
    private val settings: ChangeFeedSettings,
    private val metrics: ChangeFeedMetrics,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    /** One round: every subscription due now, delivered until it catches up or fails. */
    @Synchronized
    fun dispatch() {
        val now = clock.instant()
        store.all().filter { it.dueAt(now) }.forEach { subscription ->
            if (standing.stands(subscription.owner)) {
                deliver(subscription, now)
            } else {
                store.save(subscription.copy(enabled = false))
                LogEvents.changefeedSubscriptionDisabled(subscription.id, "its owner is no longer registered")
            }
        }
        metrics.lag(lag(now))
        metrics.sequence(log.head().latestSequence)
    }

    private fun deliver(
        subscription: Subscription,
        now: Instant,
    ) {
        var current: Subscription? = subscription
        while (current != null) current = step(current, now)
    }

    /** The next batch: the subscription moved past it, or null when it has caught up or failed. */
    private fun step(
        subscription: Subscription,
        now: Instant,
    ): Subscription? {
        val query = ChangeQuery(cursor = subscription.lastDeliveredSequence, limit = settings.batchSize, filters = subscription.filters)
        val page =
            try {
                feed.page(subscription.owner, query)
            } catch (expired: CursorExpiredException) {
                deadLetter(subscription, now, expired)
                null
            }
        return when {
            page == null -> null
            page.items.isNotEmpty() -> post(subscription, page, now)
            // Nothing the owner may see or wants, but the log moved on: so does the subscription.
            page.nextCursor > subscription.lastDeliveredSequence ->
                subscription.copy(lastDeliveredSequence = page.nextCursor).also(store::save)
            else -> null
        }
    }

    /** Posts one batch; the subscription moved past it, or null when it failed. */
    @Suppress("ReturnCount") // Refused before sending, refused by the receiver, or delivered.
    private fun post(
        subscription: Subscription,
        page: ChangePage,
        now: Instant,
    ): Subscription? {
        val first = page.items.first().sequence
        val last = page.items.last().sequence
        val deliveryId = UUID.nameUUIDFromBytes("${subscription.id}:$first-$last".toByteArray()).toString()
        val problems = validator.problems(subscription.url)
        if (problems.isNotEmpty()) {
            failed(
                subscription,
                DeliveryAttempt(deliveryId, first, last, now, DeliveryStatus.FAILED, null, problems.joinToString("; ")),
                now,
            )
            return null
        }
        val body =
            objectMapper.writeValueAsBytes(
                mapOf("subscriptionId" to subscription.id, "events" to page.items.map(ChangeEventWire::of)),
            )
        val secret = store.secret(subscription.id).orEmpty()
        val headers =
            mapOf(
                "Content-Type" to "application/json",
                SIGNATURE to "sha256=" + sign(secret, body),
                RANGE to "$first-$last",
                DELIVERY_ID to deliveryId,
            )
        val response = sender.post(subscription.url, body, headers)
        if (!response.delivered) {
            val error = response.error ?: "the receiver answered ${response.status}"
            failed(subscription, DeliveryAttempt(deliveryId, first, last, now, DeliveryStatus.FAILED, response.status, error), now)
            return null
        }
        store.recordAttempt(subscription.id, DeliveryAttempt(deliveryId, first, last, now, DeliveryStatus.DELIVERED, response.status, null))
        metrics.delivery(succeeded = true)
        val moved = subscription.copy(lastDeliveredSequence = page.nextCursor, failures = 0, nextAttemptAt = null)
        store.save(moved)
        return moved
    }

    private fun failed(
        subscription: Subscription,
        attempt: DeliveryAttempt,
        now: Instant,
    ) {
        store.recordAttempt(subscription.id, attempt)
        metrics.delivery(succeeded = false)
        val failures = subscription.failures + 1
        if (failures >= settings.maxAttempts) {
            store.save(subscription.copy(enabled = false, failures = failures, deadLetteredAt = now, nextAttemptAt = null))
            metrics.deadLettered()
            LogEvents.changefeedSubscriptionDeadlettered(subscription.id, failures, attempt.error.orEmpty())
        } else {
            store.save(subscription.copy(failures = failures, nextAttemptAt = now.plus(settings.backoffAfter(failures))))
            LogEvents.changefeedDeliveryFailed(subscription.id, failures, attempt.error.orEmpty())
        }
    }

    /** A subscription behind the log can never catch up, so it is given up on at once. */
    private fun deadLetter(
        subscription: Subscription,
        now: Instant,
        expired: CursorExpiredException,
    ) {
        val cursor = subscription.lastDeliveredSequence
        val error = "cursor expired: the change log now begins at ${expired.oldestSequence}"
        val deliveryId = UUID.nameUUIDFromBytes("${subscription.id}:expired-$cursor".toByteArray()).toString()
        store.recordAttempt(subscription.id, DeliveryAttempt(deliveryId, cursor, cursor, now, DeliveryStatus.FAILED, null, error))
        store.save(subscription.copy(enabled = false, deadLetteredAt = now, nextAttemptAt = null))
        metrics.deadLettered()
        LogEvents.changefeedSubscriptionDeadlettered(subscription.id, subscription.failures, error)
    }

    /** How long the oldest event any live subscription has yet to receive has waited, in seconds. */
    private fun lag(now: Instant): Double =
        store
            .all()
            .filter { it.enabled && it.deadLetteredAt == null }
            .mapNotNull { log.after(it.lastDeliveredSequence, 1).firstOrNull() }
            .maxOfOrNull { Duration.between(it.occurredAt, now).toMillis().coerceAtLeast(0) / MILLIS_PER_SECOND }
            ?: 0.0

    companion object {
        const val SIGNATURE = "X-Sdlc-Signature"
        const val RANGE = "X-Sdlc-Sequence-Range"
        const val DELIVERY_ID = "X-Sdlc-Delivery-Id"
        private const val MILLIS_PER_SECOND = 1000.0
        private const val HMAC = "HmacSHA256"

        /** The hex HMAC-SHA256 of [body] under [secret], as a receiver computes it to check a batch. */
        fun sign(
            secret: String,
            body: ByteArray,
        ): String {
            val mac = Mac.getInstance(HMAC)
            mac.init(SecretKeySpec(secret.toByteArray(), HMAC))
            return HexFormat.of().formatHex(mac.doFinal(body))
        }
    }
}
