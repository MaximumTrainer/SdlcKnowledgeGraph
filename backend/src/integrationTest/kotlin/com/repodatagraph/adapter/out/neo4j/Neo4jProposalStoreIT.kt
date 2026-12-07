package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalCursor
import com.repodatagraph.domain.model.ProposalFilter
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalPayload
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.ProposalStore
import com.repodatagraph.support.Neo4jTestcontainersConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.neo4j.core.Neo4jClient
import java.time.Instant
import java.util.UUID

/**
 * Proposals in Neo4j (#74, ADR-0025): a Proposal meta node keyed by its id, holding its payload as
 * JSON and its provenance as the agent's inference; looked up by what it is about, paged in creation
 * order; decided once, and logged on the change feed in the same statement that decides it.
 *
 * Each test proposes facts about keys of its own, so what other tests wrote is never counted.
 */
@SpringBootTest
@Import(Neo4jTestcontainersConfig::class)
class Neo4jProposalStoreIT {
    @Autowired
    private lateinit var store: ProposalStore

    @Autowired
    private lateinit var graphStore: GraphStore

    @Autowired
    private lateinit var neo4jClient: Neo4jClient

    private val run = UUID.randomUUID().toString().take(8)
    private val createdAt = Instant.parse("2026-12-01T10:00:00Z")

    private fun proposal(
        id: String,
        target: String = "Team:payments-$run",
        at: Instant = createdAt,
        type: String = "Team",
        proposedBy: String = "copilot",
    ) = Proposal(
        id = "$id-$run",
        kind = ProposalKind.NODE,
        payload = ProposalPayload(type, mapOf("name" to "payments-$run", "tags" to listOf("a", "b"), "replicas" to 3)),
        status = ProposalStatus.PENDING,
        targetKey = target,
        proposedBy = proposedBy,
        proposedByKind = "agent",
        confidence = 0.9,
        rationale = "the CODEOWNERS file names it",
        evidence = listOf("CODEOWNERS:3", "https://example.test/x"),
        createdAt = at,
        warnings = listOf("toId not found"),
    )

    @Test
    fun `a proposal reads back as it was made, payload and all`() {
        val made = proposal("read")
        store.create(made)

        assertThat(store.find(made.id)).isEqualTo(made)
        assertThat(graphStore.findNode(NodeKey("Proposal", made.id))?.provenance?.sourceSystem).isEqualTo("agent:copilot")
        assertThat(graphStore.findNode(NodeKey("Proposal", made.id))?.provenance?.inferred).isTrue()
    }

    @Test
    fun `a pending proposal and the latest rejection are found by what they are about`() {
        val target = "Team:target-$run"
        val older = proposal("older", target).copy(status = ProposalStatus.REJECTED, decidedAt = createdAt.plusSeconds(10), reason = "no")
        val newer =
            proposal(
                "newer",
                target,
            ).copy(status = ProposalStatus.REJECTED, decidedAt = createdAt.plusSeconds(20), reason = "still no")
        val pending = proposal("pending", target)
        listOf(older, newer, pending).forEach(store::create)

        assertThat(store.pendingFor(target)?.id).isEqualTo(pending.id)
        assertThat(store.lastRejectedFor(target)?.id).isEqualTo(newer.id)
        assertThat(store.pendingFor("Team:nothing-$run")).isNull()
    }

    @Test
    fun `a proposal that supersedes a rejection marks it and links to it`() {
        val rejected = proposal("rejected").copy(status = ProposalStatus.REJECTED, decidedAt = createdAt, reason = "no")
        store.create(rejected)
        val reopened = proposal("reopened").copy(supersedes = rejected.id)
        store.create(reopened)

        assertThat(store.find(rejected.id)?.status).isEqualTo(ProposalStatus.SUPERSEDED)
        val linked =
            neo4jClient
                .query("MATCH (:Proposal { key: ${'$'}from })-[:SUPERSEDES]->(old:Proposal) RETURN old.key")
                .bindAll(mapOf("from" to reopened.id))
                .fetchAs(String::class.java)
                .all()
        assertThat(linked).containsExactly(rejected.id)
    }

    @Test
    fun `a page is in creation order after the cursor, filtered by status, type and proposer`() {
        val first = proposal("a", "Team:a-$run", createdAt.plusSeconds(1), proposedBy = "pager-$run")
        val second = proposal("b", "Team:b-$run", createdAt.plusSeconds(2), proposedBy = "pager-$run")
        val other = proposal("c", "Service:c-$run", createdAt.plusSeconds(3), type = "Service", proposedBy = "pager-$run")
        listOf(second, other, first).forEach(store::create)
        val mine = ProposalFilter(ProposalStatus.PENDING, "Team", "agent:pager-$run")

        assertThat(store.page(mine, null, 10).map { it.id }).containsExactly(first.id, second.id)
        assertThat(store.page(mine, ProposalCursor(first.createdAt, first.id), 10).map { it.id }).containsExactly(second.id)
        assertThat(store.page(ProposalFilter(null, null, "pager-$run"), null, 2).map { it.id }).containsExactly(first.id, second.id)
    }

    @Test
    fun `a proposal is decided once, and the decision is logged on the change feed`() {
        val made = proposal("decide")
        store.create(made)
        val accepted = made.copy(status = ProposalStatus.ACCEPTED, decidedAt = createdAt.plusSeconds(60), decidedBy = "alice")

        assertThat(store.decide(accepted)).isTrue()
        assertThat(store.decide(accepted.copy(status = ProposalStatus.REJECTED, reason = "late"))).isFalse()

        assertThat(store.find(made.id)?.status).isEqualTo(ProposalStatus.ACCEPTED)
        assertThat(store.find(made.id)?.decidedBy).isEqualTo("alice")
        val ops =
            neo4jClient
                .query("MATCH (e:ChangeEvent { targetType: 'Proposal', targetKey: ${'$'}key }) RETURN e.op")
                .bindAll(mapOf("key" to made.id))
                .fetchAs(String::class.java)
                .all()
        assertThat(ops).containsExactly("proposal.accepted")
    }

    @Test
    fun `the pending and stale counts are what the gauges read`() {
        val before = store.counts(createdAt.plusSeconds(1))
        store.create(proposal("stale", "Team:stale-$run", createdAt))
        store.create(proposal("fresh", "Team:fresh-$run", createdAt.plusSeconds(5)))

        val after = store.counts(createdAt.plusSeconds(1))
        assertThat(after.pending - before.pending).isEqualTo(2)
        assertThat(after.stale - before.stale).isEqualTo(1)
    }
}
