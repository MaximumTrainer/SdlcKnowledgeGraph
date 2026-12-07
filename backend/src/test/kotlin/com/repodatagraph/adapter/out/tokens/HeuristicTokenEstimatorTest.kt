package com.repodatagraph.adapter.out.tokens

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import kotlin.math.abs

/**
 * The dependency-free estimate a pack's budget is measured with (#79, FR7; docs/adr/0022): its rule,
 * and its calibration against cl100k_base, counted exactly by JTokkit, on every golden pack: within
 * 15 % of the exact count, so a budget estimated here is one a model would see.
 */
class HeuristicTokenEstimatorTest {
    private val heuristic = HeuristicTokenEstimator()
    private val exact = JTokkitTokenEstimator()

    @Test
    fun `each line costs its characters over three, rounded up and at least one, and a heading two more`() {
        assertEquals(0, heuristic.estimate(""))
        assertEquals(1, heuristic.estimate("a"))
        assertEquals(1, heuristic.estimate("abc\n"))
        assertEquals(2, heuristic.estimate("abcd"))
        assertEquals(1 + 1, heuristic.estimate("ab\n\n"), "an empty line still costs a token")
        assertEquals(2 + 2, heuristic.estimate("# Hi!"))
        assertEquals("heuristic", heuristic.name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("goldens")
    fun `the estimate of a golden pack is within 15 percent of cl100k_base`(name: String) {
        val golden = File(DIRECTORY, name)
        val text = golden.readText()
        val estimated = heuristic.estimate(text)
        val counted = exact.estimate(text)

        val error = abs(estimated - counted).toDouble() / counted
        val percent = "%.1f".format(error * 100)
        assertTrue(error <= TOLERANCE, "${golden.name}: estimated $estimated, cl100k_base counts $counted ($percent %)")
    }

    @Test
    fun `the exact estimator counts as cl100k_base does`() {
        assertEquals("cl100k", exact.name)
        assertEquals(2, exact.estimate("hello world"))
    }

    companion object {
        private const val TOLERANCE = 0.15

        private val DIRECTORY = File(System.getProperty("user.dir"), "../eval/golden/context-packs")

        @JvmStatic
        fun goldens(): List<String> =
            DIRECTORY
                .listFiles { file -> file.isFile }
                .orEmpty()
                .map { it.name }
                .sorted()
                .also { check(it.isNotEmpty()) { "no golden packs under eval/golden/context-packs" } }
    }
}
