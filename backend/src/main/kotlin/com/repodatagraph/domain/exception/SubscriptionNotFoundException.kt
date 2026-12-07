package com.repodatagraph.domain.exception

/**
 * A subscription that does not exist, or is not the caller's to see (#76, FR5): the two are answered
 * alike, 404, so a subscription's existence is not revealed to anyone but its owner.
 */
class SubscriptionNotFoundException(
    val id: String,
) : RuntimeException("subscription $id not found")
