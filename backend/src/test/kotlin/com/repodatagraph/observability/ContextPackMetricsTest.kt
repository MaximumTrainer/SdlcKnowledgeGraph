package com.repodatagraph.observability

import com.repodatagraph.domain.model.BudgetUsed
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackExclusions
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackManifest
import com.repodatagraph.domain.model.RenderedPack
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What packs cost and leave out (#79): packs by format, their tokens, and what each reason left out. */
class ContextPackMetricsTest {
    private val meters = SimpleMeterRegistry()
    private val metrics = ContextPackMetrics(meters)

    private fun pack(
        format: PackFormat,
        tokens: Int,
    ) = RenderedPack(
        body = "",
        format = format,
        manifest =
            PackManifest(
                candidates = 9,
                includedNodes = 4,
                includedEdges = 3,
                includedStubs = 0,
                excluded = PackExclusions(2, 1, emptyList(), 3, truncatedCandidates = false),
                requested = PackBudget(maxTokens = 2000),
                used = BudgetUsed(3, tokens, tokens * 3),
                estimator = "heuristic",
                asOf = null,
                policyRevision = null,
                citations = emptyMap(),
            ),
    )

    @Test
    fun `each pack is counted by format, its tokens summed, and what it left out counted by reason`() {
        metrics.record(pack(PackFormat.MARKDOWN, 400))
        metrics.record(pack(PackFormat.MARKDOWN, 600))
        metrics.record(pack(PackFormat.JSONLD, 1000))

        assertEquals(2.0, meters.counter("sdlc.context.packs", "format", "markdown").count())
        assertEquals(1.0, meters.counter("sdlc.context.packs", "format", "jsonld").count())
        val tokens = meters.summary("sdlc.context.pack.tokens")
        assertEquals(3, tokens.count())
        assertEquals(2000.0, tokens.totalAmount())
        assertEquals(6.0, meters.counter("sdlc.context.pack.excluded", "reason", "below_confidence").count())
        assertEquals(3.0, meters.counter("sdlc.context.pack.excluded", "reason", "policy").count())
        assertEquals(9.0, meters.counter("sdlc.context.pack.excluded", "reason", "budget").count())
    }
}
