package com.repodatagraph.domain.port.`in`

import com.repodatagraph.domain.model.CreatedSubscription
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.model.SubscriptionDraft
import com.repodatagraph.domain.policy.Subject

/**
 * Managing webhook subscriptions (#76, FR5). A subscription is its creator's own: listed, removed and
 * inspected by them or an administrator, and not found by anyone else.
 */
interface SubscriptionUseCase {
    fun create(
        subject: Subject,
        draft: SubscriptionDraft,
    ): CreatedSubscription

    fun list(subject: Subject): List<Subscription>

    fun delete(
        subject: Subject,
        id: String,
    )

    fun deliveries(
        subject: Subject,
        id: String,
        limit: Int,
    ): List<DeliveryAttempt>
}
