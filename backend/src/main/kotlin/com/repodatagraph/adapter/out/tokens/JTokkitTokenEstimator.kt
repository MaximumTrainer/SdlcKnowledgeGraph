package com.repodatagraph.adapter.out.tokens

import com.knuddels.jtokkit.Encodings
import com.knuddels.jtokkit.api.EncodingType
import com.repodatagraph.domain.port.out.TokenEstimator

/**
 * Exact cl100k_base counts (#79, FR7), by JTokkit, for a deployment that sets
 * `contextpack.tokenizer=cl100k` and puts `com.knuddels:jtokkit` on the classpath. The API does not
 * ship it: the heuristic is calibrated against it, and an estimate needs no dependency.
 */
class JTokkitTokenEstimator : TokenEstimator {
    private val encoding = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE)

    override val name: String = NAME

    override fun estimate(text: String): Int = encoding.countTokensOrdinary(text)

    companion object {
        const val NAME = "cl100k"
        const val ENCODINGS = "com.knuddels.jtokkit.Encodings"
    }
}
