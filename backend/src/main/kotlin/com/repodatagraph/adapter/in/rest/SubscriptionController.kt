package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.rest.dto.DeliveryAttemptResponse
import com.repodatagraph.adapter.`in`.rest.dto.DeliveryListResponse
import com.repodatagraph.adapter.`in`.rest.dto.SubscriptionListResponse
import com.repodatagraph.adapter.`in`.rest.dto.SubscriptionRequest
import com.repodatagraph.adapter.`in`.rest.dto.SubscriptionResponse
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.port.`in`.SubscriptionUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/**
 * Outbound webhooks on the change feed (#76, FR5): subscribe one and be shown its secret once, list
 * one's own, remove one, and read its recent delivery attempts. An agent may not manage one here,
 * whatever its scopes (agents.rego); a subscription that is not the caller's is not found.
 */
@RestController
@Tag(name = "Change feed", description = "The graph's changes, in order, as a page, a stream or webhooks")
class SubscriptionController(
    private val subscriptions: SubscriptionUseCase,
    private val subjects: CurrentSubject,
) {
    @PostMapping("/api/v1/subscriptions")
    @Operation(
        summary = "Subscribe a webhook to the change feed",
        description =
            "Batches of the feed after the head of the log, filtered as `GET /api/v1/changes` filters and read as the " +
                "creator, are posted to `url` signed with the secret this answer shows, once. The url must use https and " +
                "must not resolve inside the network the API runs in. Every problem with the request is named at once (400).",
    )
    fun create(
        @RequestBody request: SubscriptionRequest,
    ): ResponseEntity<SubscriptionResponse> {
        val created = subscriptions.create(subjects.current(), request.toDraft())
        return ResponseEntity
            .created(URI.create("/api/v1/subscriptions/${created.subscription.id}"))
            .body(SubscriptionResponse.of(created.subscription, created.secret))
    }

    @GetMapping("/api/v1/subscriptions")
    @Operation(summary = "The caller's subscriptions; an administrator's are everyone's", description = "Never with a secret.")
    fun list(): SubscriptionListResponse =
        SubscriptionListResponse(subscriptions.list(subjects.current()).map { SubscriptionResponse.of(it) })

    @DeleteMapping("/api/v1/subscriptions/{id}")
    @Operation(summary = "Remove a subscription", description = "Its secret and its delivery attempts go with it.")
    fun delete(
        @PathVariable id: String,
    ): ResponseEntity<Void> {
        subscriptions.delete(subjects.current(), id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/api/v1/subscriptions/{id}/deliveries")
    @Operation(summary = "A subscription's recent delivery attempts, newest first")
    fun deliveries(
        @PathVariable id: String,
        @RequestParam(required = false) limit: Int?,
    ): DeliveryListResponse {
        val bounded = limit ?: DEFAULT_DELIVERIES
        if (bounded !in 1..MAX_DELIVERIES) throw InvalidQueryParameterException("limit", "limit must be 1 to $MAX_DELIVERIES")
        return DeliveryListResponse(subscriptions.deliveries(subjects.current(), id, bounded).map(DeliveryAttemptResponse::of))
    }

    private companion object {
        const val DEFAULT_DELIVERIES = 20
        const val MAX_DELIVERIES = 100
    }
}
