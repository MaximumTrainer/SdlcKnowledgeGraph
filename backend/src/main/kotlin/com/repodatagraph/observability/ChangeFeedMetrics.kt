package com.repodatagraph.observability

import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.DerivedEvent
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The change feed (#76, NFR), registered at zero so a dashboard has a series before the first event:
 *
 * - `sdlc_changefeed_sequence`, the newest sequence in the log;
 * - `sdlc_changefeed_stream_clients`, the clients following the stream now;
 * - `sdlc_changefeed_deliveries_total{outcome}`, webhook attempts, delivered or failed;
 * - `sdlc_changefeed_deadletters_total`, subscriptions given up on;
 * - `sdlc_changefeed_derived_total{op}`, work item lifecycle events derived (#89), by kind;
 * - `sdlc_changefeed_lag_seconds`, how long the oldest event any subscription has yet to receive has
 *   waited, the largest across them.
 *
 * No label names a subscription: their ids are unbounded, and a subscription's own state is in its
 * deliveries list.
 */
@Component
class ChangeFeedMetrics(
    meters: MeterRegistry,
) {
    private val sequence = AtomicLong()
    private val clients = AtomicInteger()
    private val lag = AtomicReference(0.0)
    private var sequenceSource: (() -> Long)? = null
    private val delivered = meters.counter(DELIVERIES, OUTCOME, "delivered")
    private val failed = meters.counter(DELIVERIES, OUTCOME, "failed")
    private val deadLetters: Counter = meters.counter(DEAD_LETTERS)
    private val derivedByOp: Map<ChangeOp, Counter> = DERIVED_OPS.associateWith { meters.counter(DERIVED, OP, it.wireName) }

    init {
        Gauge
            .builder(SEQUENCE, this) { it.latestSequence().toDouble() }
            .description("The newest sequence in the change log")
            .register(meters)
        Gauge
            .builder(STREAM_CLIENTS, clients) { it.get().toDouble() }
            .description("Clients following the change stream")
            .register(meters)
        Gauge
            .builder(LAG, lag) { it.get() }
            .description("Seconds the oldest event a subscription has yet to receive has waited")
            .register(meters)
    }

    /** Reads the newest sequence from [source] whenever the gauge is scraped. */
    fun watchSequence(source: () -> Long) {
        sequenceSource = source
    }

    fun sequence(value: Long) = sequence.set(value)

    fun streamClients(count: Int) = clients.set(count)

    fun delivery(succeeded: Boolean) = (if (succeeded) delivered else failed).increment()

    fun deadLettered() = deadLetters.increment()

    fun lag(seconds: Double) = lag.set(seconds)

    /** Counts [events], each by its kind; called once they are in the log. */
    fun derived(events: List<DerivedEvent>) = events.forEach { derivedByOp[it.op]?.increment() }

    private fun latestSequence(): Long {
        // A scrape must not fail for want of the database: it reports the last value it read.
        sequenceSource?.let { source -> runCatching(source).onSuccess { sequence.set(it) } }
        return sequence.get()
    }

    private companion object {
        const val SEQUENCE = "sdlc.changefeed.sequence"
        const val STREAM_CLIENTS = "sdlc.changefeed.stream.clients"
        const val DELIVERIES = "sdlc.changefeed.deliveries"
        const val DEAD_LETTERS = "sdlc.changefeed.deadletters"
        const val LAG = "sdlc.changefeed.lag.seconds"
        const val DERIVED = "sdlc.changefeed.derived"
        const val OUTCOME = "outcome"
        const val OP = "op"
        val DERIVED_OPS =
            listOf(ChangeOp.WORK_ITEM_LIVE, ChangeOp.WORK_ITEM_REGRESSED, ChangeOp.DEPLOYMENT_FAILED, ChangeOp.DEPLOYMENT_LINEAGE_UNKNOWN)
    }
}
