package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Which events a reader's filters keep (#76, FR2): `types` keeps a node of a listed type and an edge
 * touching one; `edgeTypes` keeps an edge of a listed type, and on its own keeps edges only;
 * `keyPrefix` keeps an event whose target key, or either end's key, starts with it.
 */
class ChangeFiltersTest {
    private val at = Instant.parse("2026-12-01T10:00:00Z")

    private fun node(
        type: String,
        key: String,
    ) = ChangeEvent(1, at, ChangeOp.NODE_CREATED, type, key, subjectId = "dan", subjectKind = "user")

    private fun edge(
        type: String,
        from: String,
        to: String,
    ) = ChangeEvent(
        2,
        at,
        ChangeOp.EDGE_CREATED,
        NodeKey.parse(from).type,
        NodeKey.parse(from).key,
        edge = ChangedEdge(type, from, to),
        subjectId = "dan",
        subjectKind = "user",
    )

    private val repository = node("Repository", "github.com/acme/payments")
    private val team = node("Team", "platform")
    private val owned = edge("OWNED_BY", "Repository:github.com/acme/payments", "Team:platform")
    private val depends = edge("DEPENDS_ON", "Service:api", "Service:db")

    @Test
    fun `no filter keeps everything`() {
        listOf(repository, team, owned, depends).forEach { assertTrue(ChangeFilters().matches(it)) }
    }

    @Test
    fun `types keeps a node of a listed type, and an edge touching one`() {
        val filters = ChangeFilters(types = setOf("Team"))

        assertTrue(filters.matches(team))
        assertFalse(filters.matches(repository))
        assertTrue(filters.matches(owned), "the edge's far end is a Team")
        assertFalse(filters.matches(depends))
    }

    @Test
    fun `edgeTypes alone keeps edges of those types and no nodes`() {
        val filters = ChangeFilters(edgeTypes = setOf("DEPENDS_ON"))

        assertTrue(filters.matches(depends))
        assertFalse(filters.matches(owned))
        assertFalse(filters.matches(repository))
    }

    @Test
    fun `types and edgeTypes together keep nodes of those types and edges of those edge types touching them`() {
        val filters = ChangeFilters(types = setOf("Repository"), edgeTypes = setOf("OWNED_BY"))

        assertTrue(filters.matches(repository))
        assertTrue(filters.matches(owned))
        assertFalse(filters.matches(team))
        assertFalse(filters.matches(edge("DEPENDS_ON", "Repository:github.com/acme/payments", "Library:npm/left-pad")))
    }

    @Test
    fun `keyPrefix keeps a target, or either end of an edge, whose key starts with it`() {
        val filters = ChangeFilters(keyPrefix = "github.com/acme/")

        assertTrue(filters.matches(repository))
        assertFalse(filters.matches(team))
        assertTrue(filters.matches(owned))
        assertTrue(filters.matches(edge("OWNED_BY", "Repository:github.com/other/x", "Team:github.com/acme/platform")))
        assertFalse(filters.matches(depends))
    }
}
