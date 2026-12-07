package com.repodatagraph.application.proposals

import com.repodatagraph.domain.model.AutoAcceptPolicy
import java.time.Duration

/**
 * How the review queue behaves (#74, ADR-0025).
 *
 * @param rejectionTtl how long a rejection stops the same fact being proposed again
 * @param staleAfter how long a proposal may wait before the stale gauge counts it
 * @param autoAccept when a proposal may land without a curator; off unless an operator turns it on
 */
data class ProposalSettings(
    val rejectionTtl: Duration = Duration.ofDays(DEFAULT_REJECTION_TTL_DAYS),
    val staleAfter: Duration = Duration.ofDays(DEFAULT_STALE_AFTER_DAYS),
    val autoAccept: AutoAcceptPolicy = AutoAcceptPolicy(),
) {
    companion object {
        const val DEFAULT_REJECTION_TTL_DAYS = 90L
        const val DEFAULT_STALE_AFTER_DAYS = 14L
    }
}
