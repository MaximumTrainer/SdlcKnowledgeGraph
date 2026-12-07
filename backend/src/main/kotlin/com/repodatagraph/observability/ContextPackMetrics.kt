package com.repodatagraph.observability

import com.repodatagraph.domain.model.RenderedPack
import io.micrometer.core.instrument.DistributionSummary
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * What context packs cost and leave out (#79, NFR): `sdlc_context_packs_total{format}` counts them,
 * `sdlc_context_pack_tokens` is the estimated size of each, and
 * `sdlc_context_pack_excluded_total{reason}` counts the nodes left out by confidence, by the policy
 * and by the budget. Every label is a closed set.
 */
@Component
class ContextPackMetrics(
    private val meters: MeterRegistry,
) {
    fun record(pack: RenderedPack) {
        meters.counter(PACKS, FORMAT, pack.format.wire).increment()
        DistributionSummary
            .builder(TOKENS)
            .description("Estimated tokens of each context pack's body")
            .baseUnit("tokens")
            .register(meters)
            .record(
                pack.manifest.used.tokens
                    .toDouble(),
            )
        val excluded = pack.manifest.excluded
        excludedBy(BELOW_CONFIDENCE, excluded.belowConfidence)
        excludedBy(POLICY, excluded.byPolicy)
        excludedBy(BUDGET, excluded.overBudgetCount)
    }

    private fun excludedBy(
        reason: String,
        count: Int,
    ) = meters.counter(EXCLUDED, REASON, reason).increment(count.toDouble())

    private companion object {
        const val PACKS = "sdlc.context.packs"
        const val TOKENS = "sdlc.context.pack.tokens"
        const val EXCLUDED = "sdlc.context.pack.excluded"
        const val FORMAT = "format"
        const val REASON = "reason"
        const val BELOW_CONFIDENCE = "below_confidence"
        const val POLICY = "policy"
        const val BUDGET = "budget"
    }
}
