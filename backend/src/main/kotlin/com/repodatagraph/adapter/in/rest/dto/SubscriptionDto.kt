package com.repodatagraph.adapter.`in`.rest.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.DeliveryAttempt
import com.repodatagraph.domain.model.Subscription
import com.repodatagraph.domain.model.SubscriptionDraft
import io.swagger.v3.oas.annotations.media.Schema

/** The filters of a subscription, as the change feed's query parameters name them. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ChangeFiltersDto(
    @field:Schema(description = "Node types followed, and edges touching them", example = "[\"Repository\"]")
    val types: List<String>? = null,
    @field:Schema(description = "Edge types followed", example = "[\"DEPENDS_ON\"]")
    val edgeTypes: List<String>? = null,
    @field:Schema(description = "A key prefix a followed node, or an edge end, has", example = "github.com/acme/")
    val keyPrefix: String? = null,
    @field:Schema(description = "A node whose neighbourhood is followed, Type:key", example = "Service:payments-api")
    val nodeId: String? = null,
    @field:Schema(description = "Hops of nodeId's neighbourhood followed, 1 or 2", example = "1")
    val depth: Int? = null,
    @field:Schema(
        description = "Kinds of event followed, such as work_item.live; family.* follows a family, such as work_item.*",
        example = "[\"work_item.live\"]",
    )
    val ops: List<String>? = null,
    @field:Schema(
        description = "Environment tiers whose derived events are followed: production, pre_production, development, other",
        example = "[\"production\"]",
    )
    val environmentTiers: List<String>? = null,
) {
    fun toFilters() =
        ChangeFilters(
            types = types.orEmpty().toCollection(linkedSetOf()),
            edgeTypes = edgeTypes.orEmpty().toCollection(linkedSetOf()),
            keyPrefix = keyPrefix?.takeIf { it.isNotEmpty() },
            nodeId = nodeId?.takeIf { it.isNotBlank() },
            depth = depth,
            ops = ops.orEmpty().toCollection(linkedSetOf()),
            environmentTiers = environmentTiers.orEmpty().toCollection(linkedSetOf()),
        )

    companion object {
        fun of(filters: ChangeFilters) =
            ChangeFiltersDto(
                types = filters.types.toList().ifEmpty { null },
                edgeTypes = filters.edgeTypes.toList().ifEmpty { null },
                keyPrefix = filters.keyPrefix,
                nodeId = filters.nodeId,
                depth = filters.depth,
                ops = filters.ops.toList().ifEmpty { null },
                environmentTiers = filters.environmentTiers.toList().ifEmpty { null },
            )
    }
}

/** A request to subscribe a webhook to the change feed. */
data class SubscriptionRequest(
    @field:Schema(description = "What to call it", example = "ops-hook")
    val name: String = "",
    @field:Schema(description = "Where to post batches: https, and not inside the network", example = "https://hooks.example.com/sdlc")
    val url: String,
    val filters: ChangeFiltersDto? = null,
) {
    fun toDraft() = SubscriptionDraft(name, url, filters?.toFilters() ?: ChangeFilters())
}

/** A subscription as its owner sees it; with its secret only in the answer to creating it. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "Subscription")
data class SubscriptionResponse(
    val id: String,
    @field:Schema(description = "The secret batches are signed with; shown once, when the subscription is created")
    val secret: String?,
    val name: String,
    val url: String,
    val filters: ChangeFiltersDto,
    @field:Schema(description = "False once it is dead-lettered, or its owner may no longer act")
    val enabled: Boolean,
    @field:Schema(description = "Who created it, and whom its batches are read as")
    val createdBy: String,
    val createdAt: String,
    @field:Schema(description = "The last sequence delivered, or passed over by its filters")
    val lastDeliveredSequence: Long,
    @field:Schema(description = "Attempts failed in a row since the last delivery")
    val failures: Int,
    @field:Schema(description = "When it was given up on, after its last allowed attempt")
    val deadLetteredAt: String?,
    @field:Schema(description = "When a failed batch is next tried")
    val nextAttemptAt: String?,
) {
    companion object {
        fun of(
            subscription: Subscription,
            secret: String? = null,
        ) = SubscriptionResponse(
            id = subscription.id,
            secret = secret,
            name = subscription.name,
            url = subscription.url,
            filters = ChangeFiltersDto.of(subscription.filters),
            enabled = subscription.enabled,
            createdBy = subscription.owner.id,
            createdAt = subscription.createdAt.toString(),
            lastDeliveredSequence = subscription.lastDeliveredSequence,
            failures = subscription.failures,
            deadLetteredAt = subscription.deadLetteredAt?.toString(),
            nextAttemptAt = subscription.nextAttemptAt?.toString(),
        )
    }
}

data class SubscriptionListResponse(
    val items: List<SubscriptionResponse>,
)

/** One delivery attempt, newest first in a subscription's deliveries. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "DeliveryAttempt")
data class DeliveryAttemptResponse(
    @field:Schema(description = "The batch's idempotency key, the same on every attempt at it (X-Sdlc-Delivery-Id)")
    val deliveryId: String,
    @field:Schema(description = "The last sequence in the batch")
    val sequence: Long,
    @field:Schema(description = "The batch's first and last sequence (X-Sdlc-Sequence-Range)", example = "13-14")
    val sequenceRange: String,
    val attemptedAt: String,
    @field:Schema(allowableValues = ["delivered", "failed"])
    val status: String,
    @field:Schema(description = "The receiver's HTTP status; absent when it could not be reached")
    val responseCode: Int?,
    @field:Schema(description = "Why the attempt failed")
    val error: String?,
) {
    companion object {
        fun of(attempt: DeliveryAttempt) =
            DeliveryAttemptResponse(
                deliveryId = attempt.deliveryId,
                sequence = attempt.lastSequence,
                sequenceRange = "${attempt.firstSequence}-${attempt.lastSequence}",
                attemptedAt = attempt.attemptedAt.toString(),
                status = attempt.status.wireName,
                responseCode = attempt.responseCode,
                error = attempt.error,
            )
    }
}

data class DeliveryListResponse(
    val items: List<DeliveryAttemptResponse>,
)
