package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * What a run consulted (#78 FR3): the node ids its queries answered, the most recent kept up to a
 * bound, each once, with the query that last answered it.
 */
class ConsultedBufferTest {
    @Test
    fun `what is added goes after what was there, in the order it came`() {
        val merged = ConsultedBuffer.merge(listOf(Consulted("A:1", "q1")), listOf(Consulted("B:2", "q2"), Consulted("C:3", "q2")), 10)

        assertEquals(listOf("A:1", "B:2", "C:3"), merged.map { it.nodeId })
    }

    @Test
    fun `a node consulted again moves to the end, named by the query that answered it last`() {
        val merged = ConsultedBuffer.merge(listOf(Consulted("A:1", "q1"), Consulted("B:2", "q1")), listOf(Consulted("A:1", "q2")), 10)

        assertEquals(listOf(Consulted("B:2", "q1"), Consulted("A:1", "q2")), merged)
    }

    @Test
    fun `a node named twice in one answer is kept once`() {
        val merged = ConsultedBuffer.merge(emptyList(), listOf(Consulted("A:1", "q"), Consulted("A:1", "q")), 10)

        assertEquals(listOf(Consulted("A:1", "q")), merged)
    }

    @Test
    fun `past the bound the oldest are dropped`() {
        val existing = (1..5).map { Consulted("A:$it", "q") }

        val merged = ConsultedBuffer.merge(existing, listOf(Consulted("B:1", "q"), Consulted("B:2", "q")), 4)

        assertEquals(listOf("A:4", "A:5", "B:1", "B:2"), merged.map { it.nodeId })
    }

    @Test
    fun `only node ids are kept, never an edge's or a malformed one`() {
        val ids =
            ConsultedIds.of(
                mapOf(
                    "owners" to
                        listOf(
                            mapOf("team" to mapOf("id" to "Team:payments-team", "key" to "payments-team")),
                            mapOf("via" to listOf(mapOf("id" to "OWNED_BY:Repository:x>Team:y"))),
                        ),
                    "node" to mapOf("id" to "Repository:github.com/acme/payments"),
                    "other" to mapOf("id" to "no-colon"),
                ),
            )

        assertEquals(listOf("Team:payments-team", "Repository:github.com/acme/payments"), ids)
    }
}
