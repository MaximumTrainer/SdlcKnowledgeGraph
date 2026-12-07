package com.repodatagraph.domain.model

import com.repodatagraph.domain.policy.Subject
import java.time.Instant

/**
 * An outbound webhook (#76, FR5): the change feed, filtered by [filters] and read as its [owner],
 * posted in signed batches to [url] from [lastDeliveredSequence] on.
 *
 * @param failures attempts that have failed since the last delivery; the subscription is
 *   dead-lettered, and disabled, when they reach the deployment's maximum
 * @param nextAttemptAt when a failed batch may be tried again; null when nothing is waiting
 */
data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    val filters: ChangeFilters,
    val enabled: Boolean,
    val owner: Subject,
    val createdAt: Instant,
    val lastDeliveredSequence: Long,
    val failures: Int = 0,
    val deadLetteredAt: Instant? = null,
    val nextAttemptAt: Instant? = null,
) {
    /** Whether the dispatcher should try it at [now]. */
    fun dueAt(now: Instant): Boolean = enabled && deadLetteredAt == null && (nextAttemptAt == null || !now.isBefore(nextAttemptAt))

    companion object {
        /** The type the policy judges a subscription as, declared in the ontology as a meta type. */
        const val NODE_TYPE = "Subscription"
    }
}

/** What a caller asks for when subscribing. */
data class SubscriptionDraft(
    val name: String,
    val url: String,
    val filters: ChangeFilters = ChangeFilters(),
)

/** A new subscription and its signing secret, which is shown this once and never again. */
data class CreatedSubscription(
    val subscription: Subscription,
    val secret: String,
)

/** How a delivery attempt ended. */
enum class DeliveryStatus(
    val wireName: String,
) {
    DELIVERED("delivered"),
    FAILED("failed"),
}

/**
 * One attempt to deliver a batch (#76, FR6): which events, when, and what the receiver answered.
 *
 * @param deliveryId the batch's idempotency key, the same on every attempt at the same range
 * @param responseCode the receiver's HTTP status, or null when it could not be reached
 */
data class DeliveryAttempt(
    val deliveryId: String,
    val firstSequence: Long,
    val lastSequence: Long,
    val attemptedAt: Instant,
    val status: DeliveryStatus,
    val responseCode: Int?,
    val error: String?,
)
