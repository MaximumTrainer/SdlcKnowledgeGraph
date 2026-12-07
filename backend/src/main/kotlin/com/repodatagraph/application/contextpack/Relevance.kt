package com.repodatagraph.application.contextpack

import com.repodatagraph.config.ContextPackProperties
import com.repodatagraph.domain.model.PackNode
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/**
 * How relevant a node is to a pack around anchors (#79, FR3; docs/adr/0022):
 *
 * ```
 * score = w_d · 1/(1 + distance) + w_c · confidence + w_r · recency + w_t · typeWeight[type]
 * recency = max(0, 1 − ageDays(observedAt) / 365)
 * ```
 *
 * with the weights of `contextpack.weights` and `contextpack.type-weights` (0.4, 0.3, 0.1, 0.2 and
 * Team 1.0, Service 1.0, Repository 0.9, ... by default). [confidence] is the node's best path's; its
 * age is counted in whole days to the pack's `asOf`, or to now. A node no source dated has no recency.
 * An anchor scores 1.0. The score is rounded to four places, so it orders the same however it was
 * summed, and [ORDER] breaks a tie by type and then key, so the order is total.
 */
class Relevance(
    private val properties: ContextPackProperties = ContextPackProperties(),
) {
    private val typeWeights = properties.typeWeights.mapKeys { it.key.lowercase() }

    fun score(
        type: String,
        distance: Int,
        confidence: Double,
        observedAt: Instant?,
        at: Instant,
    ): Double {
        val weights = properties.weights
        val raw =
            weights.distance / (1 + distance) +
                weights.confidence * confidence +
                weights.recency * recency(observedAt, at) +
                weights.type * typeWeight(type)
        return round(raw)
    }

    fun typeWeight(type: String): Double = typeWeights[type.lowercase()] ?: properties.otherTypeWeight

    companion object {
        const val ANCHOR = 1.0
        private const val DAYS_A_YEAR = 365.0
        private const val PLACES = 10_000.0

        /** 1 for a fact seen today or later, falling to 0 a year on; 0 for one never dated. */
        fun recency(
            observedAt: Instant?,
            at: Instant,
        ): Double {
            observedAt ?: return 0.0
            val days = Duration.between(observedAt, at).toDays().coerceAtLeast(0)
            return (1.0 - days / DAYS_A_YEAR).coerceAtLeast(0.0)
        }

        fun round(value: Double): Double = (value * PLACES).roundToLong() / PLACES

        /** What a budget left out, as the manifest lists it: the most relevant first, a tie broken by type and key. */
        val LEFT_OUT: Comparator<PackNode> =
            compareByDescending<PackNode> { it.relevance }
                .thenBy { it.node.type }
                .thenBy { it.node.key.key }

        /** Anchors first, then the most relevant, a tie broken by type and then key. */
        val ORDER: Comparator<PackNode> =
            compareByDescending<PackNode> { it.anchor }
                .thenByDescending { it.relevance }
                .thenBy { it.node.type }
                .thenBy { it.node.key.key }
    }
}
