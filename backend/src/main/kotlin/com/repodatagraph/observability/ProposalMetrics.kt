package com.repodatagraph.observability

import com.repodatagraph.domain.model.ProposalCounts
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicReference

/**
 * The review queue (#74, NFR):
 *
 * - `sdlc_proposals_total{kind, proposed_by_kind, outcome}`, proposals made and decided: pending,
 *   duplicate, previously_rejected, already_asserted, auto_accepted, accepted, rejected;
 * - `sdlc_proposals_pending`, the proposals waiting for a person, as last counted;
 * - `sdlc_proposals_stale`, those of them older than `proposals.stale-after`.
 *
 * No label names a proposer: their ids are unbounded. The gauges read NaN until the first count.
 */
@Component
class ProposalMetrics(
    private val meters: MeterRegistry,
) {
    private val last = AtomicReference<ProposalCounts?>(null)

    init {
        Gauge
            .builder(PENDING, last) { it.get()?.pending?.toDouble() ?: Double.NaN }
            .description("Proposals waiting for a person to accept or reject them, as last counted")
            .register(meters)
        Gauge
            .builder(STALE, last) { it.get()?.stale?.toDouble() ?: Double.NaN }
            .description("Pending proposals older than proposals.stale-after, as last counted")
            .register(meters)
    }

    fun outcome(
        kind: String,
        proposedByKind: String,
        outcome: String,
    ) {
        Counter
            .builder(PROPOSALS)
            .description("Proposals made and decided, by what became of them")
            .tag(KIND, kind)
            .tag(PROPOSED_BY_KIND, proposedByKind)
            .tag(OUTCOME, outcome)
            .register(meters)
            .increment()
    }

    fun counts(counts: ProposalCounts) = last.set(counts)

    private companion object {
        const val PROPOSALS = "sdlc.proposals"
        const val PENDING = "sdlc.proposals.pending"
        const val STALE = "sdlc.proposals.stale"
        const val KIND = "kind"
        const val PROPOSED_BY_KIND = "proposed_by_kind"
        const val OUTCOME = "outcome"
    }
}
