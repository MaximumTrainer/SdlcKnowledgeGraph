package com.repodatagraph.domain.exception

/** A subscription the rules refuse (#76, FR5), with every problem named at once. Answered 400. */
class InvalidSubscriptionException(
    val problems: List<String>,
) : RuntimeException("invalid subscription: " + problems.joinToString("; "))
