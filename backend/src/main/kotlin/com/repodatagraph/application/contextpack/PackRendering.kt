package com.repodatagraph.application.contextpack

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.port.`in`.SourceFreshnessUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.domain.port.out.PackRenderer
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.TokenEstimator
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * What a rendered pack needs beside #96's walk (#79): the anchors' selector, the policy and whose
 * request it is, a renderer for each format, the token estimator, how far behind each source is,
 * the bounds and weights, and the clock a pack's moment is read from.
 */
@Component
class PackRendering(
    val selector: CandidateSelector,
    val policy: PolicyDecisionPoint,
    val subjects: CurrentSubject,
    renderers: List<PackRenderer>,
    val estimator: TokenEstimator,
    val sources: SourceFreshnessUseCase,
    val properties: ContextPackProperties = ContextPackProperties(),
    val clock: Clock = Clock.systemUTC(),
) {
    private val byFormat = renderers.associateBy { it.format }

    fun renderer(format: PackFormat): PackRenderer = byFormat[format] ?: error("no renderer for ${format.wire}")
}
