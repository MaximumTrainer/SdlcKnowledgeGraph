package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.lifecycle.RetiredReason
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.DerivedEventLog
import com.repodatagraph.domain.port.out.FactLifecycle
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.OntologyStateStore
import com.repodatagraph.support.Neo4jTestcontainersConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.neo4j.core.Neo4jClient
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The change log written in the same transaction as every mutation (#76, FR1), against a real Neo4j:
 * one event per change, with the right op and the names of what changed; none for a write that
 * changed nothing; a gap-free sequence however many writers race for it; and no write without its
 * event - a write whose event cannot be recorded is not made.
 *
 * Each test works under names of its own and reads only the events about them. The context is shared
 * with the other Neo4j suites, whose deployments the background derivation (#89) turns into events
 * on this same log some time after they were written; each test starts once derivation has caught up,
 * so the only writer of the log while it runs is the test itself.
 */
@SpringBootTest
@Import(Neo4jTestcontainersConfig::class)
class Neo4jChangeLogIT {
    @Autowired
    private lateinit var graphStore: GraphStore

    @Autowired
    private lateinit var lifecycle: FactLifecycle

    @Autowired
    private lateinit var changeLog: ChangeLog

    @Autowired
    private lateinit var ontologyState: OntologyStateStore

    @Autowired
    private lateinit var derivedEvents: DerivedEventLog

    @Autowired
    private lateinit var neo4jClient: Neo4jClient

    private val suffix = UUID.randomUUID().toString()
    private val now = Instant.parse("2026-12-01T10:00:00Z")

    private fun stated(
        at: Instant = now,
        validTo: Instant? = null,
    ) = Provenance(sourceSystem = "manual", ingestedAt = at, validFrom = at, validTo = validTo, writtenBy = "dan", principalType = "user")

    private fun team(
        name: String,
        email: String? = null,
        validTo: Instant? = null,
    ): NodeKey {
        val key = NodeKey("Team", "$name-$suffix")
        graphStore.upsertNode(
            GraphNode(key, mapOf("name" to key.key, "email" to email).filterValues { it != null }, stated(validTo = validTo)),
        )
        return key
    }

    /** The events about this test's nodes written since [after], in order. */
    private fun eventsSince(after: Long): List<ChangeEvent> =
        changeLog.after(after, LIMIT).filter { it.targetKey.endsWith(suffix) || it.edge?.toId?.endsWith(suffix) == true }

    private fun latest(): Long = changeLog.head().latestSequence

    @BeforeEach
    fun derivationHasCaughtUp() {
        val deadline = System.nanoTime() + DERIVATION_TIMEOUT.toNanos()
        // Caught up when no event lies past where it has read; not the counter, which can sit past the
        // last event when a sequence was taken and its write undone.
        while (changeLog.after(derivedEvents.derivedThrough(), 1).isNotEmpty()) {
            check(System.nanoTime() < deadline) { "derivation did not reach the head of the change log in $DERIVATION_TIMEOUT" }
            Thread.sleep(POLL_MILLIS)
        }
    }

    @Test
    fun `creating a node logs node created, naming the properties it was given and who gave them`() {
        val before = latest()

        team("created", email = "platform@acme.example")

        val event = eventsSince(before).single()
        assertThat(event.op).isEqualTo(ChangeOp.NODE_CREATED)
        assertThat(event.targetType).isEqualTo("Team")
        assertThat(event.targetKey).isEqualTo("created-$suffix")
        assertThat(event.changedProperties).containsExactlyInAnyOrder("name", "email")
        assertThat(event.subjectId).isEqualTo("dan")
        assertThat(event.subjectKind).isEqualTo("user")
        assertThat(event.sourceSystem).isEqualTo("manual")
        assertThat(event.sequence).isGreaterThan(before)
    }

    @Test
    fun `stating a node again as it is logs nothing, and changing it logs what changed`() {
        team("restated", email = "a@acme.example")
        val before = latest()

        team("restated", email = "a@acme.example")
        assertThat(eventsSince(before)).isEmpty()

        team("restated", email = "b@acme.example")
        val event = eventsSince(before).single()
        assertThat(event.op).isEqualTo(ChangeOp.NODE_UPDATED)
        assertThat(event.changedProperties).containsExactly("email")
    }

    @Test
    fun `retiring and restoring a node are logged as such, through the store and through the lifecycle`() {
        val key = team("retired")
        val before = latest()

        team("retired", validTo = now.plusSeconds(60))
        team("retired")
        lifecycle.retire(key, now.plusSeconds(120), RetiredReason.SOURCE_DELETED)

        assertThat(eventsSince(before).map { it.op })
            .containsExactly(ChangeOp.NODE_RETIRED, ChangeOp.NODE_RESTORED, ChangeOp.NODE_RETIRED)
    }

    @Test
    fun `an edge is logged when it is created, not when it is stated again, and when it is deleted`() {
        val repository = NodeKey("Repository", "github.com/acme/changelog-$suffix")
        graphStore.upsertNode(
            GraphNode(
                repository,
                mapOf(
                    "url" to "https://${repository.key}",
                    "defaultBranch" to "main",
                    "topics" to emptyList<String>(),
                    "codeowners" to emptyList<String>(),
                ),
                stated(),
            ),
        )
        val owner = team("owner")
        val before = latest()

        graphStore.upsertEdge(GraphEdge("OWNED_BY", repository, owner, emptyMap(), stated()))
        graphStore.upsertEdge(GraphEdge("OWNED_BY", repository, owner, emptyMap(), stated()))
        graphStore.deleteEdge("OWNED_BY", repository, owner)

        val events = eventsSince(before)
        assertThat(events.map { it.op }).containsExactly(ChangeOp.EDGE_CREATED, ChangeOp.EDGE_DELETED)
        assertThat(events[0].targetType).isEqualTo("Repository")
        assertThat(events[0].targetKey).isEqualTo(repository.key)
        assertThat(events[0].edge?.type).isEqualTo("OWNED_BY")
        assertThat(events[0].edge?.fromId).isEqualTo(repository.id)
        assertThat(events[0].edge?.toId).isEqualTo(owner.id)
    }

    @Test
    fun `deleting a node with its edges logs each edge, then the node`() {
        val left = team("left")
        val right = NodeKey("Service", "right-$suffix")
        graphStore.upsertNode(GraphNode(right, mapOf("name" to right.key), stated()))
        graphStore.upsertEdge(GraphEdge("OWNED_BY", right, left, emptyMap(), stated()))
        val before = latest()

        graphStore.deleteNode(left, cascade = true)

        assertThat(eventsSince(before).map { it.op }).containsExactly(ChangeOp.EDGE_DELETED, ChangeOp.NODE_DELETED)
    }

    @Test
    fun `racing writers still make a gap-free sequence, one event each`() {
        val before = latest()
        val pool = Executors.newFixedThreadPool(WRITERS)
        try {
            val writes = (1..WRITES).map { index -> pool.submit { team("race-$index") } }
            for (write in writes) write.get(1, TimeUnit.MINUTES)
        } finally {
            pool.shutdown()
        }

        val written = changeLog.after(before, LIMIT)
        assertThat(written.map { it.sequence }).isEqualTo(((before + 1)..(before + WRITES)).toList())
        assertThat(written.map { it.targetKey }.toSet()).hasSize(WRITES)
        assertThat(latest()).isEqualTo(before + WRITES)
    }

    @Test
    fun `a write whose event cannot be recorded is not made`() {
        // The next sequence is already taken, so recording the event breaks its uniqueness constraint.
        val next = latest() + 1
        neo4jClient
            .query("CREATE (:ChangeEvent { key: toString(${'$'}next), sequence: ${'$'}next, op: 'node.created', occurredAt: datetime() })")
            .bindAll(mapOf("next" to next))
            .run()
        try {
            val key = NodeKey("Team", "orphan-$suffix")

            assertThrows<RuntimeException> { graphStore.upsertNode(GraphNode(key, mapOf("name" to key.key), stated())) }

            assertThat(graphStore.findNode(key)).isNull()
        } finally {
            neo4jClient.query("MATCH (e:ChangeEvent { sequence: ${'$'}next }) DETACH DELETE e").bindAll(mapOf("next" to next)).run()
            // Past the sequence it took, and never back: a counter behind the log's events fails every write after.
            neo4jClient
                .query("MATCH (c:ChangeFeed) SET c.sequence = CASE WHEN c.sequence < ${'$'}next THEN ${'$'}next ELSE c.sequence END")
                .bindAll(mapOf("next" to next))
                .run()
        }
    }

    @Test
    fun `the graph's own records are not logged`() {
        val before = latest()
        val key = NodeKey("ConnectorState", "changelog-$suffix")

        graphStore.upsertNode(GraphNode(key, mapOf("connector" to key.key), stated()))

        assertThat(eventsSince(before)).isEmpty()
    }

    @Test
    fun `a new ontology version is logged as the Ontology changing, and the same one is not`() {
        val previous = ontologyState.storedVersions().single()
        val before = latest()
        try {
            ontologyState.recordVersion("99.0.0", now)
            ontologyState.recordVersion("99.0.0", now)

            val events = changeLog.after(before, LIMIT).filter { it.targetType == "Ontology" }
            assertThat(events).hasSize(1)
            assertThat(events.single().op).isEqualTo(ChangeOp.NODE_UPDATED)
            assertThat(events.single().targetKey).isEqualTo("99.0.0")
            assertThat(events.single().changedProperties).containsExactly("version")
        } finally {
            ontologyState.recordVersion(previous, now)
        }
    }

    @Test
    fun `trimming removes what is older than the cutoff and moves the oldest sequence past it`() {
        team("old")
        val old = latest()
        neo4jClient
            .query("MATCH (e:ChangeEvent) WHERE e.sequence <= ${'$'}old SET e.occurredAt = datetime() - duration({days: 400})")
            .bindAll(mapOf("old" to old))
            .run()
        team("recent")

        val trimmed = changeLog.trim(Instant.now().minus(Duration.ofDays(300)))

        assertThat(trimmed).isGreaterThanOrEqualTo(1)
        assertThat(changeLog.head().oldestSequence).isEqualTo(old + 1)
        assertThat(changeLog.after(0, LIMIT).map { it.sequence }.minOrNull()).isEqualTo(old + 1)
    }

    @Test
    fun `since finds the first event at or after an instant`() {
        val before = latest()
        team("since")
        val event = eventsSince(before).single()

        assertThat(changeLog.firstAtOrAfter(event.occurredAt)).isLessThanOrEqualTo(event.sequence)
        assertThat(changeLog.firstAtOrAfter(Instant.now().plus(Duration.ofDays(1)))).isNull()
    }

    private companion object {
        const val LIMIT = 10_000
        const val WRITERS = 8
        const val WRITES = 40
        val DERIVATION_TIMEOUT: Duration = Duration.ofSeconds(60)
        const val POLL_MILLIS = 50L
    }
}
