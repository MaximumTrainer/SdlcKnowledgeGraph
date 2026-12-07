package com.repodatagraph.application

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.NodeSearch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.core.io.DefaultResourceLoader
import java.time.Instant

/**
 * Resolving an identifier an agent was handed (#97 FR-2): a node id, a git remote in any form, a cloud
 * ARN, a ServiceNow sys_id or number, or a bare key, each to the one node it names; and a search
 * bounded to a page.
 */
class NodeLookupServiceTest {
    private val store = mock<GraphStore>()
    private val search = mock<NodeSearch>()
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val lookup = NodeLookupService(store, search, registry)

    private fun node(
        type: String,
        key: String,
    ) = GraphNode(NodeKey(type, key), emptyMap(), Provenance.manual(Instant.EPOCH))

    @Test
    fun `a node id resolves to its node`() {
        val team = node("Team", "platform")
        whenever(store.findNode(NodeKey("Team", "platform"))).thenReturn(team)

        assertEquals(team, lookup.resolve("Team:platform"))
    }

    @Test
    fun `a git remote in any form resolves to its repository`() {
        val payments = node("Repository", "github.com/acme/payments")
        whenever(store.findNode(NodeKey("Repository", "github.com/acme/payments"))).thenReturn(payments)

        listOf("git@github.com:Acme/Payments.git", "https://github.com/acme/payments", "github.com/acme/payments").forEach {
            assertEquals(payments, lookup.resolve(it), it)
        }
    }

    @Test
    fun `an ARN resolves to the cloud resource it names`() {
        val arn = "arn:aws:lambda:eu-west-1:1:function:payments-api"
        val lambda = node("CloudResource", "aws:$arn")
        whenever(store.findNode(NodeKey("CloudResource", "aws:$arn"))).thenReturn(lambda)

        assertEquals(lambda, lookup.resolve(arn))
    }

    @Test
    fun `a ServiceNow number resolves to the record that carries it`() {
        val change = node("ChangeRequest", "servicenow:acme:9d3c")
        whenever(store.findNodes(any(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())
        whenever(
            store.findNodes(eq("ChangeRequest"), eq(mapOf("number" to "CHG0001234")), anyOrNull(), anyOrNull()),
        ).thenReturn(listOf(change))

        assertEquals(change, lookup.resolve("CHG0001234"))
    }

    @Test
    fun `a bare key resolves when one type holds it`() {
        val team = node("Team", "platform")
        whenever(store.findNodes(any(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())
        whenever(store.findNode(any<NodeKey>())).thenReturn(null)
        whenever(store.findNode(NodeKey("Team", "platform"))).thenReturn(team)

        assertEquals(team, lookup.resolve("platform"))
    }

    @Test
    fun `an identifier that names nothing resolves to nothing`() {
        whenever(store.findNodes(any(), any(), anyOrNull(), anyOrNull())).thenReturn(emptyList())

        assertNull(lookup.resolve("nothing-at-all"))
    }

    @Test
    fun `a search is bounded to a page and to the types the registry knows`() {
        whenever(search.search("pay", "Repository", 50)).thenReturn(listOf(node("Repository", "github.com/acme/payments")))

        assertEquals(1, lookup.search("pay", "Repository", 500).size)
        assertEquals(emptyList<GraphNode>(), lookup.search("pay", "Nonsense", 5))
    }
}
