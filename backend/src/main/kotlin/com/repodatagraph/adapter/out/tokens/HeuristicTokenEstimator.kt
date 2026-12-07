package com.repodatagraph.adapter.out.tokens

import com.repodatagraph.domain.port.out.TokenEstimator

/**
 * Tokens estimated without a tokenizer (#79, FR7; docs/adr/0022): each line costs its characters
 * over [CHARS_PER_TOKEN], rounded up and at least one, and a Markdown heading two more for the
 * structure a model reads into it. The text after the last newline is a line; nothing after it is
 * not.
 *
 * #79 suggested four characters a token, which is English prose. A pack is not prose: ids, keys,
 * URLs and `conf=0.95` split into short tokens, and on the golden packs four characters a token
 * undercounts cl100k_base by 16 to 27 %. Three is within 5 % on the Markdown packs and 12 % on the
 * JSON ones (docs/adr/0022), and `HeuristicTokenEstimatorTest` holds it within 15 % of cl100k_base
 * on every golden pack, so a budget estimated here is close to the budget a model would see.
 */
class HeuristicTokenEstimator : TokenEstimator {
    override val name: String = NAME

    override fun estimate(text: String): Int {
        if (text.isEmpty()) return 0
        val lines = text.split('\n').let { if (text.endsWith('\n')) it.dropLast(1) else it }
        return lines.sumOf { line ->
            val tokens = maxOf(1, ceil(line.length))
            if (line.startsWith("#")) tokens + HEADING else tokens
        }
    }

    private fun ceil(chars: Int): Int = kotlin.math.ceil(chars / CHARS_PER_TOKEN).toInt()

    companion object {
        const val NAME = "heuristic"

        /** Characters a token, as cl100k_base splits a pack. */
        const val CHARS_PER_TOKEN = 3.0

        /** What a heading costs beyond its characters. */
        const val HEADING = 2
    }
}
