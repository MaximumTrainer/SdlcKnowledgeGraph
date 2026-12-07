package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * How an outcome names the decision behind it (#78 FR4): a `decisionRef` field, or a
 * `Sdlc-Decision: <ref>` line in a commit message's trailers or a pull request's body.
 */
class DecisionRefMatcherTest {
    @Test
    fun `a commit trailer names the decision`() {
        val message =
            "Bump shared-lib to 2.1\n\nOpened by copilot.\n\n" +
                "Sdlc-Decision: 3f2e1d0c-9b8a-4766-8544-332211009988\nCo-Authored-By: x\n"

        assertEquals("3f2e1d0c-9b8a-4766-8544-332211009988", DecisionRefMatcher.inText(message))
    }

    @Test
    fun `a line in a pull request body names it, whatever its case and spacing`() {
        assertEquals("ref-1", DecisionRefMatcher.inText("## Why\r\nbecause\r\n  sdlc-decision:   ref-1  \r\n"))
    }

    @Test
    fun `text that only mentions the trailer names nothing`() {
        assertNull(DecisionRefMatcher.inText("Add the Sdlc-Decision: trailer to commits"))
        assertNull(DecisionRefMatcher.inText(null))
        assertNull(DecisionRefMatcher.inText(""))
    }

    @Test
    fun `a field holds the bare ref, or the trailer pasted whole`() {
        assertEquals("ref-1", DecisionRefMatcher.of("ref-1"))
        assertEquals("ref-1", DecisionRefMatcher.of(" Sdlc-Decision: ref-1 "))
        assertNull(DecisionRefMatcher.of("   "))
        assertNull(DecisionRefMatcher.of(null))
        assertNull(DecisionRefMatcher.of("two words"), "a ref has no spaces")
        assertNull(DecisionRefMatcher.of("x".repeat(129)), "a ref is bounded")
    }
}
