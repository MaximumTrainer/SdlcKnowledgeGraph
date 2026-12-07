package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.model.Direction
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.IncidentEdge
import com.repodatagraph.domain.model.NeighbourStep
import com.repodatagraph.domain.model.Neighbours
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.GraphStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant

/**
 * The neighbourhood a subscription follows (#76, FR7), read at delivery time: the node's neighbours
 * one or two hops out along any edge, in either direction, at most 5000 of them - and whether the
 * limit cut it short.
 */
class GraphNeighbourhoodResolverTest {
    private val graph: GraphStore = mock()
    private val at = Instant.parse("2026-12-01T10:00:00Z")
    private val api = NodeKey("Service", "api")

    private fun hop(
        from: NodeKey,
        to: NodeKey,
    ) = IncidentEdge(
        GraphEdge("DEPENDS_ON", from, to, emptyMap(), Provenance("manual", ingestedAt = at, validFrom = at)),
        Direction.OUTGOING,
        GraphNode(to, emptyMap(), Provenance("manual", ingestedAt = at, validFrom = at)),
    )

    @Test
    fun `depth 1 is the node's direct neighbours`() {
        whenever(graph.neighbourhood(any(), any())).thenReturn(Neighbours(listOf(hop(api, NodeKey("Service", "db"))), truncated = false))

        val found = GraphNeighbourhoodResolver(graph).around("Service:api", 1)

        assertEquals(setOf("Service:db"), found.ids)
        assertEquals(false, found.truncated)
        val step = argumentCaptor<NeighbourStep>()
        verify(graph).neighbourhood(any(), step.capture())
        assertEquals(Direction.BOTH, step.firstValue.direction)
        assertEquals(5000, step.firstValue.limit)
    }

    @Test
    fun `depth 2 walks one more hop from those, and says when the limit cut it`() {
        val db = NodeKey("Service", "db")
        whenever(graph.neighbourhood(any(), any()))
            .thenReturn(Neighbours(listOf(hop(api, db)), truncated = false))
            .thenReturn(Neighbours(listOf(hop(db, NodeKey("CloudResource", "rds"))), truncated = true))

        val found = GraphNeighbourhoodResolver(graph).around("Service:api", 2)

        assertEquals(setOf("Service:db", "CloudResource:rds"), found.ids)
        assertEquals(true, found.truncated)
        verify(graph, times(2)).neighbourhood(any(), any())
    }
}
