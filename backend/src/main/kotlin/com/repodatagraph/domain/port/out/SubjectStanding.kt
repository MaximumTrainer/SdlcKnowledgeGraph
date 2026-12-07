package com.repodatagraph.domain.port.out

import com.repodatagraph.domain.policy.Subject

/**
 * Whether a subject is still one the graph acts for (#76, FR5): a service principal or agent while
 * its registration holds. A subscription whose owner has lost it stops delivering. A user's standing
 * is the identity provider's, which the graph cannot see between their requests, so a user stands.
 */
fun interface SubjectStanding {
    fun stands(subject: Subject): Boolean
}
