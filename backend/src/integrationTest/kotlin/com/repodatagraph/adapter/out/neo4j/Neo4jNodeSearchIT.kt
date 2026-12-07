package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.NodeSearch
import com.repodatagraph.support.Neo4jTestcontainersConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Instant
import java.util.UUID

/**
 * Searching the graph by part of a name or key (#97 FR-2 `find_node`): case-insensitive, nearest
 * match first, only the type asked for when one is, never a meta type, and never more than a page.
 * Each test searches for a tag of its own, so what other tests wrote is never counted.
 */
@SpringBootTest
@Import(Neo4jTestcontainersConfig::class)
class Neo4jNodeSearchIT {
    @Autowired
    private lateinit var graphStore: GraphStore

    @Autowired
    private lateinit var search: NodeSearch

    private val tag = "search" + UUID.randomUUID().toString().take(8)

    @BeforeEach
    fun seed() {
        node(NodeKey("Team", tag), mapOf("name" to tag))
        node(
            NodeKey("Repository", "github.com/acme/$tag-payments"),
            mapOf(
                "url" to "https://github.com/acme/$tag-payments",
                "name" to "$tag-payments",
            ),
        )
        node(NodeKey("Service", "$tag-ledger"), mapOf("name" to "${tag.uppercase()}-Ledger"))
    }

    private fun node(
        key: NodeKey,
        props: Map<String, Any?>,
    ) = graphStore.upsertNode(GraphNode(key, props, Provenance.manual(Instant.parse("2026-09-30T12:00:00Z"))))

    @Test
    fun `a search finds every type whose name or key holds the text, the exact match first`() {
        val found = search.search(tag, null, 10).map { it.key.toString() }

        assertThat(found).hasSize(3)
        assertThat(found.first()).isEqualTo("Team:$tag")
    }

    @Test
    fun `a search ignores case`() {
        assertThat(search.search("$tag-LEDGER", null, 10).map { it.key.type }).containsExactly("Service")
    }

    @Test
    fun `a search narrowed to a type finds only that type`() {
        assertThat(search.search(tag, "Repository", 10).map { it.key.type }).containsExactly("Repository")
    }

    @Test
    fun `a search answers no more than its limit`() {
        assertThat(search.search(tag, null, 2)).hasSize(2)
    }
}
