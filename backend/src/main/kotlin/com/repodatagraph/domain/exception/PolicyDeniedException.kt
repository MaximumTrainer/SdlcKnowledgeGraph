package com.repodatagraph.domain.exception

/**
 * The policy refused what a request asked for, found past the gate (#30, #79): a context pack anchored
 * on a node the caller may not see. Answered as the gate answers it, `403 policy denied` naming
 * [policy] and [reason].
 */
class PolicyDeniedException(
    val policy: String,
    val reason: String,
) : RuntimeException(reason)
