package com.repodatagraph.domain.port.out

/**
 * How many tokens a text costs a language model (#79, FR7): what a pack's `maxTokens` is measured in.
 * [name] is written into the manifest, so a reader knows whether the count is exact or estimated.
 */
interface TokenEstimator {
    val name: String

    fun estimate(text: String): Int
}
