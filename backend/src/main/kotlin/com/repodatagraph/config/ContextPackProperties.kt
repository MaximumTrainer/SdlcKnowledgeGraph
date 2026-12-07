package com.repodatagraph.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * `contextpack`: the bounds and the ranking of context packs (#79, docs/adr/0022).
 *
 * @param maxTokens CONTEXTPACK_MAX_TOKENS. The largest `budget.maxTokens` a request may ask for.
 * @param maxBytes CONTEXTPACK_MAX_BYTES. The largest `budget.maxBytes` a request may ask for.
 * @param candidateLimit CONTEXTPACK_CANDIDATE_LIMIT. The most nodes a pack around anchors ranks;
 *   beyond it the walk stops and the manifest says `truncatedCandidates`.
 * @param summaryProperties how many properties beyond its identity a node shows with
 *   `include.properties: summary`.
 * @param tokenizer CONTEXTPACK_TOKENIZER. `heuristic` (the default, no dependency) or `cl100k`,
 *   exact counts by JTokkit, which a deployment must then put on the classpath.
 * @param weights the weights of the relevance score a pack around anchors is ranked by.
 * @param typeWeights each node type's weight in that score, by type name in any case; a type not
 *   named weighs [otherTypeWeight].
 */
@ConfigurationProperties(prefix = "contextpack")
data class ContextPackProperties(
    val maxTokens: Int = 8_000,
    val maxBytes: Int = 65_536,
    val candidateLimit: Int = 5_000,
    val summaryProperties: Int = 4,
    val tokenizer: String = HEURISTIC,
    val weights: Weights = Weights(),
    val typeWeights: Map<String, Double> = DEFAULT_TYPE_WEIGHTS,
    val otherTypeWeight: Double = 0.3,
) {
    /** `score = distance * 1/(1+d) + confidence * c + recency * r + type * t` (#79, FR3). */
    data class Weights(
        val distance: Double = 0.4,
        val confidence: Double = 0.3,
        val recency: Double = 0.1,
        val type: Double = 0.2,
    )

    companion object {
        const val HEURISTIC = "heuristic"
        const val CL100K = "cl100k"

        val DEFAULT_TYPE_WEIGHTS: Map<String, Double> =
            mapOf(
                "Team" to 1.0,
                "Service" to 1.0,
                "Repository" to 0.9,
                "CloudResource" to 0.8,
                "Deployment" to 0.6,
                "Environment" to 0.6,
                "Pipeline" to 0.5,
                "ConfigurationItem" to 0.5,
                "Artifact" to 0.4,
            )
    }
}
