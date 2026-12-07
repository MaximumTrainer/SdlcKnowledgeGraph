package com.repodatagraph.application.eval

import com.repodatagraph.domain.port.out.EvalRunStore
import com.repodatagraph.observability.EvalMetrics
import com.repodatagraph.observability.LogEvents
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Sets the `sdlc_eval_score` gauges from the latest published run (#32 FR10) when the application is
 * ready and every `eval.metrics-refresh` after, so an instance that did not record the run reports it
 * too. A graph that cannot be read leaves the gauges as they were.
 */
@Component
class EvalMetricsRefresher(
    private val store: EvalRunStore,
    private val metrics: EvalMetrics,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun onReady() = refresh()

    @Scheduled(fixedDelayString = "\${eval.metrics-refresh:PT5M}", initialDelayString = "\${eval.metrics-refresh:PT5M}")
    fun refresh() {
        runCatching { store.latest() }
            .onSuccess { latest -> latest?.let(metrics::refresh) }
            .onFailure { LogEvents.evalMetricsFailed(it.javaClass.simpleName) }
    }
}
