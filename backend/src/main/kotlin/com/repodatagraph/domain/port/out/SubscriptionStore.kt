package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.Subscription

/** Webhook subscriptions, their signing secrets and their recent delivery attempts (#76, FR5, FR6). */
interface SubscriptionStore {
    fun create(
        subscription: Subscription,
        secret: String,
    )

    fun find(id: String): Subscription?

    fun all(): List<Subscription>

    /** Removes a subscription with its secret and attempts; false when there was none. */
    fun delete(id: String): Boolean

    /** The secret its batches are signed with, for the dispatcher only. */
    fun secret(id: String): String?

    /** Replaces the subscription's state: cursor, failures, when to try next, whether it is enabled. */
    fun save(subscription: Subscription)

    /** Records an attempt, keeping only the most recent ones. */
    fun recordAttempt(
        id: String,
        attempt: DeliveryAttempt,
    )

    /** The most recent attempts, newest first. */
    fun attempts(
        id: String,
        limit: Int,
    ): List<DeliveryAttempt>
}
