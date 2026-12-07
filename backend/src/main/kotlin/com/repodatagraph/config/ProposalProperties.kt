package com.repodatagraph.config

import com.repodatagraph.application.proposals.ProposalSettings
import com.repodatagraph.domain.model.AutoAcceptPolicy
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * `proposals`: the review queue (#74, ADR-0025). See [ProposalSettings] for what each setting does.
 *
 * @param countInterval how often the pending and stale gauges are counted
 */
@ConfigurationProperties(prefix = "proposals")
data class ProposalProperties(
    val rejectionTtl: Duration = Duration.ofDays(ProposalSettings.DEFAULT_REJECTION_TTL_DAYS),
    val staleAfter: Duration = Duration.ofDays(ProposalSettings.DEFAULT_STALE_AFTER_DAYS),
    val countInterval: Duration = Duration.ofMinutes(1),
    val autoAccept: AutoAccept = AutoAccept(),
) {
    /**
     * When a proposal may land without a curator: off by default, and an empty [allowedSubjects]
     * names nobody, so no proposer is trusted by omission.
     */
    data class AutoAccept(
        val enabled: Boolean = false,
        val minConfidence: Double = AutoAcceptPolicy.DEFAULT_MIN_CONFIDENCE,
        val allowedSubjects: Set<String> = emptySet(),
    )

    fun settings() =
        ProposalSettings(
            rejectionTtl = rejectionTtl,
            staleAfter = staleAfter,
            autoAccept = AutoAcceptPolicy(autoAccept.enabled, autoAccept.minConfidence, autoAccept.allowedSubjects),
        )
}
