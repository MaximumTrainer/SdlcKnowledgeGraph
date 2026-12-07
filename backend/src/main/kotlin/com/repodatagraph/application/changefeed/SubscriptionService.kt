package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.exception.InvalidSubscriptionException
import com.repodatagraph.domain.exception.SubscriptionNotFoundException
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.CreatedSubscription
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.model.SubscriptionDraft
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.policy.AuthzAction
import com.repodatagraph.domain.policy.AuthzRequest
import com.repodatagraph.domain.policy.AuthzResource
import com.repodatagraph.domain.policy.ResourceKind
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.port.`in`.SubscriptionUseCase
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.SubscriptionStore
import com.repodatagraph.observability.LogEvents
import java.net.URI
import java.security.SecureRandom
import java.time.Clock
import java.util.HexFormat
import java.util.UUID

/**
 * Webhook subscriptions (#76, FR5). One is checked before it is kept - where it points and what it
 * filters by, every problem named at once - and starts at the head of the log, so it receives what
 * happens from now on. Its secret is returned once, when it is made.
 *
 * A subscription is its creator's own: they list, remove and inspect it, as does a subject the policy
 * lets administer subscriptions; anyone else is told it does not exist.
 */
class SubscriptionService(
    private val store: SubscriptionStore,
    private val validator: WebhookTargetValidator,
    private val registry: OntologyRegistry,
    private val log: ChangeLog,
    private val policy: PolicyDecisionPoint,
    private val clock: Clock,
    private val ids: () -> String = { UUID.randomUUID().toString() },
    private val secrets: () -> String = ::newSecret,
) : SubscriptionUseCase {
    override fun create(
        subject: Subject,
        draft: SubscriptionDraft,
    ): CreatedSubscription {
        val problems = problems(draft)
        if (problems.isNotEmpty()) throw InvalidSubscriptionException(problems)
        val subscription =
            Subscription(
                id = ids(),
                name = draft.name.trim(),
                url = draft.url.trim(),
                filters = draft.filters,
                enabled = true,
                owner = subject,
                createdAt = clock.instant(),
                lastDeliveredSequence = log.head().latestSequence,
            )
        val secret = secrets()
        store.create(subscription, secret)
        LogEvents.changefeedSubscriptionCreated(
            subscription.id,
            subject.id,
            runCatching { URI(subscription.url).host }.getOrNull().orEmpty(),
        )
        return CreatedSubscription(subscription, secret)
    }

    override fun list(subject: Subject): List<Subscription> {
        val all = store.all()
        return if (administers(subject)) all else all.filter { owns(subject, it) }
    }

    override fun delete(
        subject: Subject,
        id: String,
    ) {
        visible(subject, id)
        store.delete(id)
        LogEvents.changefeedSubscriptionDeleted(id, subject.id)
    }

    override fun deliveries(
        subject: Subject,
        id: String,
        limit: Int,
    ): List<DeliveryAttempt> {
        visible(subject, id)
        return store.attempts(id, limit)
    }

    private fun visible(
        subject: Subject,
        id: String,
    ): Subscription {
        val subscription = store.find(id) ?: throw SubscriptionNotFoundException(id)
        if (!owns(subject, subscription) && !administers(subject)) throw SubscriptionNotFoundException(id)
        return subscription
    }

    private fun owns(
        subject: Subject,
        subscription: Subscription,
    ): Boolean = subscription.owner.id == subject.id && subscription.owner.kind == subject.kind

    private fun administers(subject: Subject): Boolean =
        policy.decide(AuthzRequest(subject, AuthzAction.ADMIN, AuthzResource(ResourceKind.NODE, Subscription.NODE_TYPE))).allow

    private fun problems(draft: SubscriptionDraft): List<String> {
        val filters = draft.filters
        return buildList {
            if (draft.name.isBlank()) add("name is required")
            addAll(validator.problems(draft.url))
            filters.types.filter { registry.nodeType(it) == null }.forEach { add("unknown node type $it") }
            filters.edgeTypes.filter { registry.edgeType(it) == null }.forEach { add("unknown edge type $it") }
            filters.nodeId?.let { id ->
                val key = runCatching { NodeKey.parse(id) }.getOrNull()
                if (key ==
                    null
                ) {
                    add("nodeId must be Type:key")
                } else if (registry.nodeType(key.type) == null) {
                    add("unknown node type ${key.type}")
                }
            }
            if (filters.depth != null && filters.nodeId == null) add("depth needs a nodeId")
            if (filters.depth != null && filters.depth !in 1..MAX_DEPTH) add("depth must be 1 or 2")
            filters.ops.filterNot(ChangeFilters::isKnownOp).forEach { add("unknown event kind $it") }
            filters.environmentTiers.filterNot(ChangeFilters::isKnownTier).forEach { add("unknown environment tier $it") }
        }
    }

    companion object {
        const val MAX_DEPTH = 2
        private const val SECRET_BYTES = 32
        private val random = SecureRandom()

        fun newSecret(): String = HexFormat.of().formatHex(ByteArray(SECRET_BYTES).also(random::nextBytes))
    }
}
