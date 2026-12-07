package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.application.changefeed.WorkItemLifecycleService
import com.repodatagraph.application.impact.TraversalFilterBuilder
import com.repodatagraph.domain.lifecycle.RetiredReason
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.LineageStatus
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.DeploymentLifecycleReads
import com.repodatagraph.domain.port.out.DerivedEventLog
import com.repodatagraph.domain.port.out.FactLifecycle
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.support.Neo4jTestcontainersConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Instant
import java.util.UUID

/**
 * Derivation as an ordered outbox (#89, FR1, FR2), against a real Neo4j: the change log is the
 * outbox, so a derived event is logged after the writes of the deployment that caused it, an event
 * whose id is already logged is not logged again, a batch whose position another round moved first
 * is dropped whole, and a deployment's snapshot reads its lineage, its environment and the deployment
 * before it - one a newer deployment retired as superseded included.
 *
 * Each test works under names of its own. The application's own derivation round runs alongside, so
 * a test waits for derivation to reach the log's head rather than assuming it ran the round itself.
 */
@SpringBootTest
@Import(Neo4jTestcontainersConfig::class)
class Neo4jWorkItemLifecycleIT {
    @Autowired
    private lateinit var graphStore: GraphStore

    @Autowired
    private lateinit var lifecycle: FactLifecycle

    @Autowired
    private lateinit var changeLog: ChangeLog

    @Autowired
    private lateinit var derivedLog: DerivedEventLog

    @Autowired
    private lateinit var reads: DeploymentLifecycleReads

    @Autowired
    private lateinit var service: WorkItemLifecycleService

    @Autowired
    private lateinit var traversals: TraversalFilterBuilder

    private val suffix = UUID.randomUUID().toString().take(8)
    private val repository = "github.com/acme/it-$suffix"
    private val workItem = "chorus://task/$suffix"
    private val at = Instant.parse("2026-09-13T11:00:00Z")
    private val manual = Provenance(sourceSystem = "manual", ingestedAt = at, validFrom = at, writtenBy = "dan", principalType = "user")

    private fun node(
        type: String,
        key: String,
        props: Map<String, Any?>,
    ): NodeKey = NodeKey(type, key).also { graphStore.upsertNode(GraphNode(it, props, manual)) }

    private fun edge(
        type: String,
        from: NodeKey,
        to: NodeKey,
    ) {
        graphStore.upsertEdge(GraphEdge(type = type, from = from, to = to, provenance = manual))
    }

    /** A change implementing this test's work item, and artifact versions of one family, [carrying] it. */
    private fun lineage(vararg versions: Pair<String, Boolean>): Map<String, NodeKey> {
        val work = node("ExternalWorkItem", workItem, mapOf("uri" to workItem, "system" to "chorus"))
        val change = node("Change", "$repository@a1b2c3", mapOf("repositoryKey" to repository, "sha" to "a1b2c3", "committedAt" to at))
        val other = node("Change", "$repository@f00d", mapOf("repositoryKey" to repository, "sha" to "f00d", "committedAt" to at))
        edge("IMPLEMENTS", change, work)
        return versions.associate { (version, carrying) ->
            val artifact =
                node(
                    "Artifact",
                    "acme/it-$suffix:$version",
                    mapOf("registry" to "ghcr.io", "name" to "acme/it-$suffix", "version" to version, "artifactType" to "container-image"),
                )
            edge("CONTAINS", artifact, if (carrying) change else other)
            version to artifact
        }
    }

    private fun environment(name: String): NodeKey =
        node(
            "Environment",
            "$name-$suffix",
            mapOf(
                "name" to "$name-$suffix",
                "type" to "production",
                "tier" to "production",
            ),
        )

    private fun deploy(
        artifact: NodeKey,
        environment: NodeKey,
        minutes: Long,
        status: String = "SUCCESS",
    ): NodeKey {
        val deployedAt = at.plusSeconds(minutes * 60)
        val deployment =
            node(
                "Deployment",
                "${artifact.key}#${environment.key}#${deployedAt.epochSecond}",
                mapOf(
                    "artifactKey" to artifact.key,
                    "environmentKey" to environment.key,
                    "artifactId" to artifact.key,
                    "environmentId" to environment.key,
                    "deployedAt" to deployedAt,
                    "status" to status,
                ),
            )
        edge("DEPLOYED_TO", artifact, deployment)
        edge("TO_ENVIRONMENT", deployment, environment)
        return deployment
    }

    /**
     * Runs derivation until it has read the whole log, its own events included, so no round that
     * follows has anything left to move the position past.
     */
    private fun derived() {
        repeat(ATTEMPTS) {
            service.deriveNext()
            if (derivedLog.derivedThrough() >= changeLog.head().latestSequence) return
            Thread.sleep(PAUSE_MILLIS)
        }
        error("derivation did not reach the head of the log")
    }

    private fun mine(): List<ChangeEvent> =
        changeLog.after(0, LIMIT).filter {
            it.derived != null && (it.targetKey == workItem || it.targetKey.contains("it-$suffix"))
        }

    @Test
    fun `a derived event is logged after every write of the deployment that caused it`() {
        val artifacts = lineage("1.4.0" to true)
        val production = environment("production")
        val deployment = deploy(artifacts.getValue("1.4.0"), production, minutes = 0)

        derived()

        val live = mine().single { it.op == ChangeOp.WORK_ITEM_LIVE }
        val placed =
            changeLog.after(0, LIMIT).last { it.edge?.type == "TO_ENVIRONMENT" && it.edge?.fromId == deployment.id }
        val created = changeLog.after(0, LIMIT).first { it.edge == null && it.targetKey == deployment.key }
        assertThat(live.sequence).isGreaterThan(placed.sequence)
        // The last of the deployment's writes the round had read: the application's own round may
        // read the log between two of them, and find the graph already holding the second.
        assertThat(live.derived?.causedBy).isBetween(created.sequence, placed.sequence)
        assertThat(live.derived?.deploymentId).isEqualTo(deployment.id)
        assertThat(live.derived?.environmentTier).isEqualTo("production")
        assertThat(live.subjectId).isEqualTo("dan")
        assertThat(live.sourceSystem).isEqualTo("manual")
    }

    @Test
    fun `an event whose id is already logged is not logged again, and a stale position appends nothing`() {
        val artifacts = lineage("1.4.0" to true)
        deploy(artifacts.getValue("1.4.0"), environment("production"), minutes = 0)
        derived()
        val live = mine().single { it.op == ChangeOp.WORK_ITEM_LIVE }
        val position = derivedLog.derivedThrough()
        val again =
            com.repodatagraph.domain.model.DerivedEvent(
                op = live.op,
                targetType = live.targetType,
                targetKey = live.targetKey,
                facts = checkNotNull(live.derived),
                subjectId = live.subjectId,
                subjectKind = live.subjectKind,
                sourceSystem = live.sourceSystem,
                syncRunId = live.syncRunId,
            )

        assertThat(derivedLog.append(position - 1, position, listOf(again))).isNull()
        assertThat(derivedLog.append(position, position, listOf(again))).isEqualTo(0)
        assertThat(mine().count { it.op == ChangeOp.WORK_ITEM_LIVE }).isEqualTo(1)
        assertThat(derivedLog.derivedThrough()).isEqualTo(position)
    }

    @Test
    fun `a deployment's snapshot reads its lineage, its environment and the deployment before it, superseded or not`() {
        val artifacts = lineage("1.3.0" to false, "1.4.0" to true)
        val production = environment("production")
        val first = deploy(artifacts.getValue("1.4.0"), production, minutes = 0)
        val rollback = deploy(artifacts.getValue("1.3.0"), production, minutes = 10)
        lifecycle.retire(first, at.plusSeconds(600), RetiredReason.SUPERSEDED)
        val traversal = traversals.lineage()

        val snapshot = checkNotNull(reads.snapshots(listOf(rollback), traversal)[rollback])
        val previous = checkNotNull(reads.previous(snapshot, traversal))

        assertThat(snapshot.environmentKey).isEqualTo(production.key)
        assertThat(snapshot.family).isEqualTo("ghcr.io/acme/it-$suffix")
        assertThat(snapshot.lineage).isEqualTo(LineageStatus.KNOWN)
        assertThat(snapshot.changes.map { it.sha }).containsExactly("f00d")
        assertThat(previous.id).isEqualTo(first.id)
        assertThat(previous.changes.single().workItems).containsExactly(workItem)
        assertThat(reads.historyOf(NodeKey("ExternalWorkItem", workItem), traversal).map { it.id })
            .containsExactlyInAnyOrder(first.id, rollback.id)
    }

    @Test
    fun `an artifact that contains no change gives its deployment an unknown lineage`() {
        val artifact =
            node(
                "Artifact",
                "acme/it-$suffix:9.9.9",
                mapOf("registry" to "ghcr.io", "name" to "acme/it-$suffix", "version" to "9.9.9", "artifactType" to "container-image"),
            )
        val deployment = deploy(artifact, environment("production"), minutes = 0)

        val snapshot = checkNotNull(reads.snapshots(listOf(deployment), traversals.lineage())[deployment])

        assertThat(snapshot.lineage).isEqualTo(LineageStatus.UNKNOWN)
        assertThat(snapshot.changes).isEmpty()
    }

    @Test
    fun `a deployment not yet placed in an environment has no snapshot`() {
        val artifacts = lineage("1.4.0" to true)
        val deployment =
            node(
                "Deployment",
                "unplaced-$suffix",
                mapOf("artifactId" to "a", "environmentId" to "e", "deployedAt" to at, "status" to "SUCCESS"),
            )
        edge("DEPLOYED_TO", artifacts.getValue("1.4.0"), deployment)

        assertThat(reads.snapshots(listOf(deployment), traversals.lineage())).isEmpty()
    }

    private companion object {
        const val LIMIT = 100_000
        const val ATTEMPTS = 100
        const val PAUSE_MILLIS = 100L
    }
}
