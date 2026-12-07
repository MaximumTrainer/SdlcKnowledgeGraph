package com.repodatagraph.eval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Relationships match as typed, directed triples, in the form they are stored (#32 FR3). */
class EdgeMatcherTest {
    private val matcher = EdgeMatcher(mapOf("OWNED_BY_REPO" to "OWNS_RESOURCE", "DEPENDED_ON_BY" to "DEPENDS_ON"))

    @Test
    fun `an inverse name is the stored type with its ends swapped`() {
        assertEquals(
            EdgeTriple("OWNS_RESOURCE", "Repository:r", "CloudResource:c"),
            matcher.stored(EdgeTriple("OWNED_BY_REPO", "CloudResource:c", "Repository:r")),
        )
        assertEquals(EdgeTriple("OWNED_BY", "Repository:r", "Team:t"), matcher.stored(EdgeTriple("OWNED_BY", "Repository:r", "Team:t")))
    }

    @Test
    fun `a relationship named either way matches`() {
        val match =
            matcher.match(
                listOf(EdgeTriple("DEPENDS_ON", "Repository:web", "Repository:payments")),
                listOf(EdgeTriple("DEPENDED_ON_BY", "Repository:payments", "Repository:web")),
            )

        assertEquals(1, match.found.size)
        assertEquals(emptyList<EdgeTriple>(), match.missing)
        assertEquals(emptyList<EdgeTriple>(), match.unexpected)
    }

    @Test
    fun `direction counts`() {
        val match =
            matcher.match(
                listOf(EdgeTriple("DEPENDS_ON", "Repository:web", "Repository:payments")),
                listOf(EdgeTriple("DEPENDS_ON", "Repository:payments", "Repository:web")),
            )

        assertEquals(0, match.found.size)
        assertEquals(listOf(EdgeTriple("DEPENDS_ON", "Repository:web", "Repository:payments")), match.missing)
        assertEquals(listOf(EdgeTriple("DEPENDS_ON", "Repository:payments", "Repository:web")), match.unexpected)
    }

    @Test
    fun `type counts`() {
        val match = matcher.match(listOf(EdgeTriple("OWNED_BY", "A:a", "B:b")), listOf(EdgeTriple("DEPENDS_ON", "A:a", "B:b")))

        assertEquals(0, match.found.size)
    }

    @Test
    fun `the same relationship returned twice counts once`() {
        val match =
            matcher.match(
                listOf(EdgeTriple("OWNS_RESOURCE", "Repository:r", "CloudResource:c")),
                listOf(
                    EdgeTriple("OWNS_RESOURCE", "Repository:r", "CloudResource:c"),
                    EdgeTriple("OWNED_BY_REPO", "CloudResource:c", "Repository:r"),
                ),
            )

        assertEquals(1, match.returned)
        assertEquals(1, match.found.size)
    }
}
