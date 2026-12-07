package com.repodatagraph.application.proposals

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.application.PropertyValidator
import com.repodatagraph.domain.exception.FactAlreadyAssertedException
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.exception.PreviouslyRejectedException
import com.repodatagraph.domain.exception.ProposalDecidedException
import com.repodatagraph.domain.exception.ProposalExistsException
import com.repodatagraph.domain.exception.ProposalNotFoundException
import com.repodatagraph.domain.exception.ProposalValidationException
import com.repodatagraph.domain.identity.DerivedProperties
import com.repodatagraph.domain.identity.GitRemoteParser
import com.repodatagraph.domain.model.AuditEvent
import com.repodatagraph.domain.model.AutoAcceptPolicy
import com.repodatagraph.domain.model.CandidateLink
import com.repodatagraph.domain.model.CandidatePage
import com.repodatagraph.domain.model.CandidateStatus
import com.repodatagraph.domain.model.GraphEdge
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.LinkedRepository
import com.repodatagraph.domain.model.LinkedResource
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.OwnerLink
import com.repodatagraph.domain.model.Principal
import com.repodatagraph.domain.model.PrincipalType
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalCounts
import com.repodatagraph.domain.model.ProposalCursor
import com.repodatagraph.domain.model.ProposalFilter
import com.repodatagraph.domain.model.ProposalListQuery
import com.repodatagraph.domain.model.ProposalOp
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.model.ProposalSubmission
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.ontology.IdentityResolver
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.FilterResult
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.LinkUseCase
import com.repodatagraph.domain.port.out.FactStorePort
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.ProposalStore
import com.repodatagraph.observability.ProposalMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.core.io.DefaultResourceLoader
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The review queue's use cases (#74) over a store held in memory and a mocked graph: who a proposal
 * is attributed to, the duplicate and tombstone rules applied, acceptance written as the curator's
 * own word and audited, rejection kept with its reason, auto-acceptance that does not launder
 * confidence, the listing filtered by the policy, and the link engine's candidates in the same queue.
 */
class ProposalServiceTest {
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val graphStore: GraphStore = mock()
    private val store = InMemoryProposalStore()
    private val audit = mutableListOf<AuditEvent>()
    private val links: LinkUseCase = mock()
    private val policy: PolicyDecisionPoint = mock()
    private val meters = SimpleMeterRegistry()
    private var clock = Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"), ZoneOffset.UTC)
    private var subject = Subject("copilot", SubjectKind.AGENT, setOf("graph:read", "graph:write"), listOf("agent-curator"))
    private var principal = Principal("copilot", PrincipalType.SERVICE, "platform-team")
    private var hidden = emptySet<String>()
    private var next = 0
    private var settings = ProposalSettings()

    private val payments = NodeKey("Repository", "github.com/acme/payments")
    private val sharedLib = NodeKey("Repository", "github.com/acme/shared-lib")

    private val dependsOn =
        ProposalSubmission(
            kind = "edge",
            type = "DEPENDS_ON",
            props = mapOf("kind" to "library"),
            fromId = payments.id,
            toId = sharedLib.id,
            confidence = 0.9,
            rationale = "declared in build.gradle.kts line 42",
            evidence = listOf("build.gradle.kts:42"),
        )

    private fun service() =
        ProposalService(
            validator = ProposalValidator(registry, IdentityResolver(), DerivedProperties(GitRemoteParser()), PropertyValidator()),
            applier = ProposalApplier(graphStore),
            store = store,
            graphStore = graphStore,
            subjects = { subject },
            principals = { principal },
            policy = policy,
            audit =
                object : FactStorePort {
                    override fun recordEvent(event: AuditEvent) {
                        audit += event
                    }

                    override fun queryEvents(repoId: String): List<AuditEvent> = emptyList()
                },
            links = links,
            settings = settings,
            metrics = ProposalMetrics(meters),
            clock = clock,
            ids = { "p-${++next}" },
        )

    init {
        whenever(policy.filter(any())).thenAnswer { invocation ->
            val request = invocation.arguments[0] as FilterRequest
            val (denied, allowed) = request.items.partition { it.type in hidden }
            FilterResult(allowed.associate { it.id to emptyList() }, denied.map { it.id })
        }
        listOf(payments, sharedLib).forEach { key ->
            whenever(graphStore.findNode(key)).thenReturn(GraphNode(key, emptyMap(), Provenance.manual()))
        }
        whenever(graphStore.upsertEdge(any())).thenAnswer { it.arguments[0] }
        whenever(graphStore.upsertNode(any())).thenAnswer { it.arguments[0] }
    }

    private fun counted(outcome: String): Double =
        meters
            .find("sdlc.proposals")
            .tags("outcome", outcome)
            .counter()
            ?.count() ?: 0.0

    private fun asAlice() {
        subject = Subject("alice", SubjectKind.USER, setOf("graph:read", "graph:write"), listOf("curator"))
        principal = Principal("alice", PrincipalType.USER)
    }

    @Test
    fun `a proposal is pending, attributed to the agent as an inference at its confidence`() {
        val proposal = service().propose(dependsOn)

        assertEquals("p-1", proposal.id)
        assertEquals(ProposalStatus.PENDING, proposal.status)
        assertEquals("copilot", proposal.proposedBy)
        assertEquals("agent", proposal.proposedByKind)
        assertEquals("agent:copilot", proposal.sourceSystem)
        assertEquals(Instant.parse("2026-12-07T10:00:00Z"), proposal.createdAt)
        assertEquals(proposal, store.find("p-1"))
        verify(graphStore, never()).upsertEdge(any())
        assertEquals(1.0, counted("pending"))
    }

    @Test
    fun `an end the graph does not hold yet is a warning, not a refusal`() {
        whenever(graphStore.findNode(sharedLib)).thenReturn(null)

        val proposal = service().propose(dependsOn)

        assertEquals(listOf("toId not found"), proposal.warnings)
        assertEquals(ProposalStatus.PENDING, proposal.status)
    }

    @Test
    fun `a pending proposal of the same fact is named, whoever proposes it again`() {
        service().propose(dependsOn)
        subject = subject.copy(id = "other-bot")

        val failure = assertThrows<ProposalExistsException> { service().propose(dependsOn.copy(confidence = 0.5)) }

        assertEquals("p-1", failure.existingId)
        assertEquals(1.0, counted("duplicate"))
    }

    @Test
    fun `an edge the graph holds unchanged is already asserted, and a changed one is an update`() {
        whenever(graphStore.findEdge("DEPENDS_ON", payments, sharedLib))
            .thenReturn(GraphEdge("DEPENDS_ON", payments, sharedLib, mapOf("kind" to "library"), Provenance.manual()))

        assertThrows<FactAlreadyAssertedException> { service().propose(dependsOn) }
        val update = service().propose(dependsOn.copy(props = mapOf("kind" to "library", "version" to "2.0")))

        assertEquals(ProposalOp.UPDATE, update.payload.op)
    }

    @Test
    fun `a curator's acceptance writes the fact as their own word, audits it and logs it`() {
        val proposed = service().propose(dependsOn)
        asAlice()

        val decision = service().accept(proposed.id)

        assertEquals(ProposalStatus.ACCEPTED, decision.proposal.status)
        assertEquals("alice", decision.proposal.decidedBy)
        assertEquals(clock.instant(), decision.proposal.decidedAt)
        assertEquals(ProposalStatus.ACCEPTED, store.find(proposed.id)?.status)
        val edge = argumentCaptor<GraphEdge>()
        verify(graphStore).upsertEdge(edge.capture())
        assertEquals("manual", edge.firstValue.provenance.sourceSystem)
        assertEquals(1.0, edge.firstValue.provenance.confidence)
        assertEquals("alice", edge.firstValue.provenance.writtenBy)
        val event = audit.single()
        assertEquals("proposal.accepted", event.eventType)
        assertEquals("alice", event.actor)
        assertEquals(
            mapOf("proposalId" to proposed.id, "targetKey" to proposed.targetKey, "proposedBy" to "agent:copilot", "subjectKind" to "user"),
            event.details,
        )
        assertEquals(1.0, counted("accepted"))
    }

    @Test
    fun `a decided proposal is not decided again`() {
        val proposed = service().propose(dependsOn)
        asAlice()
        service().reject(proposed.id, "vendored")

        val failure = assertThrows<ProposalDecidedException> { service().accept(proposed.id) }

        assertEquals(ProposalStatus.REJECTED, failure.status)
    }

    @Test
    fun `a rejection keeps its reason, and the same proposal is refused with it`() {
        val proposed = service().propose(dependsOn)
        asAlice()

        val rejected = service().reject(proposed.id, "shared-lib is vendored, not depended on")
        assertEquals(ProposalStatus.REJECTED, rejected.status)
        assertEquals("shared-lib is vendored, not depended on", rejected.reason)
        assertEquals("proposal.rejected", audit.single().eventType)

        subject = Subject("copilot", SubjectKind.AGENT, setOf("graph:write"), listOf("agent-curator"))
        val failure = assertThrows<PreviouslyRejectedException> { service().propose(dependsOn) }
        assertEquals(proposed.id, failure.proposalId)
        assertEquals("shared-lib is vendored, not depended on", failure.reason)
    }

    @Test
    fun `a rejection needs a reason`() {
        val proposed = service().propose(dependsOn)
        asAlice()

        val failure = assertThrows<ProposalValidationException> { service().reject(proposed.id, "  ") }

        assertEquals("reason", failure.errors.single().field)
    }

    @Test
    fun `new evidence with force supersedes the rejection`() {
        val proposed = service().propose(dependsOn)
        asAlice()
        service().reject(proposed.id, "vendored")
        subject = Subject("copilot", SubjectKind.AGENT, setOf("graph:write"), listOf("agent-curator"))

        val reopened = service().propose(dependsOn.copy(evidence = listOf("settings.gradle.kts includeBuild"), force = true))

        assertEquals(proposed.id, reopened.supersedes)
        assertEquals(ProposalStatus.SUPERSEDED, store.find(proposed.id)?.status)
    }

    @Test
    fun `auto-acceptance lands the fact as the agent's inference, at the confidence it gave`() {
        settings =
            ProposalSettings(autoAccept = AutoAcceptPolicy(enabled = true, minConfidence = 0.95, allowedSubjects = setOf("agent:copilot")))

        val proposal = service().propose(dependsOn.copy(confidence = 0.97))

        assertEquals(ProposalStatus.ACCEPTED, proposal.status)
        assertEquals("auto", proposal.decidedBy)
        val edge = argumentCaptor<GraphEdge>()
        verify(graphStore).upsertEdge(edge.capture())
        assertEquals("agent:copilot", edge.firstValue.provenance.sourceSystem)
        assertEquals(true, edge.firstValue.provenance.inferred)
        assertEquals(0.97, edge.firstValue.provenance.confidence)
        assertEquals(1.0, counted("auto_accepted"))
    }

    @Test
    fun `below the threshold an auto-accepting queue still waits for a curator`() {
        settings =
            ProposalSettings(autoAccept = AutoAcceptPolicy(enabled = true, minConfidence = 0.95, allowedSubjects = setOf("agent:copilot")))

        assertEquals(ProposalStatus.PENDING, service().propose(dependsOn).status)
    }

    @Test
    fun `the queue hides a proposal about what the reader may not see`() {
        service().propose(dependsOn)
        hidden = setOf("Repository")

        assertEquals(emptyList<Proposal>(), service().list(ProposalListQuery(status = "pending")).items)
        assertThrows<ProposalNotFoundException> { service().get("p-1") }
    }

    @Test
    fun `the queue pages in creation order with a cursor`() {
        val first = service().propose(dependsOn)
        clock = Clock.offset(clock, Duration.ofMinutes(1))
        val second = service().propose(dependsOn.copy(type = "RELATES_TO_CI", props = emptyMap(), toId = "ConfigurationItem:sn:x"))

        val page = service().list(ProposalListQuery(limit = 1))
        assertEquals(listOf(first.id), page.items.map { it.id })
        val rest = service().list(ProposalListQuery(cursor = page.nextCursor, limit = 1))
        assertEquals(listOf(second.id), rest.items.map { it.id })
        assertNull(rest.nextCursor)
    }

    @Test
    fun `a malformed status, cursor or limit is refused naming the parameter`() {
        assertEquals(
            "status",
            assertThrows<InvalidQueryParameterException> {
                service().list(ProposalListQuery(status = "maybe"))
            }.field,
        )
        assertEquals(
            "cursor",
            assertThrows<InvalidQueryParameterException> {
                service().list(ProposalListQuery(cursor = "not a cursor"))
            }.field,
        )
        assertEquals(
            "limit",
            assertThrows<InvalidQueryParameterException> {
                service().list(ProposalListQuery(limit = 0))
            }.field,
        )
    }

    @Test
    fun `the link engine's candidates are the queue's CANDIDATE_LINK proposals, decided through it`() {
        val candidate =
            CandidateLink(
                id = "c-1",
                resource = LinkedResource("aws:arn:aws:sqs:eu-west-1:1:billing-prod", "billing-prod", "aws", "1"),
                repository = LinkedRepository("github.com/acme/billing", "billing"),
                confidence = 0.4,
                rule = "naming",
                evidence = mapOf("name" to "billing-prod"),
                status = CandidateStatus.CONFLICT,
                createdAt = Instant.parse("2026-12-01T00:00:00Z"),
            )
        whenever(links.candidates(any())).thenReturn(CandidatePage(listOf(candidate), 1))
        whenever(links.accept("c-1")).thenReturn(
            OwnerLink(candidate.resource, candidate.repository, "manual", 1.0, false, sourceSystem = "manual"),
        )
        asAlice()

        val listed = service().list(ProposalListQuery(status = "pending", type = "CANDIDATE_LINK")).items.single()

        assertEquals("link-candidate:c-1", listed.id)
        assertEquals("CANDIDATE_LINK", listed.payload.type)
        assertEquals("CloudResource:aws:arn:aws:sqs:eu-west-1:1:billing-prod", listed.payload.fromId)
        assertEquals("Repository:github.com/acme/billing", listed.payload.toId)
        assertEquals(ProposalStatus.PENDING, listed.status)
        assertEquals("link-engine", listed.proposedBy)
        assertEquals(listOf("name=billing-prod"), listed.evidence)

        val accepted = service().accept("link-candidate:c-1")
        verify(links).accept("c-1")
        assertEquals(ProposalStatus.ACCEPTED, accepted.proposal.status)
        assertEquals("OWNS_RESOURCE", accepted.created?.edge?.type)
        assertTrue(audit.single().details["proposalId"] == "link-candidate:c-1")
    }

    /** Proposals kept in a map, filtered and paged as the Neo4j store does. */
    private class InMemoryProposalStore : ProposalStore {
        private val proposals = linkedMapOf<String, Proposal>()

        override fun create(proposal: Proposal) {
            proposal.supersedes?.let { old -> proposals[old]?.let { proposals[old] = it.copy(status = ProposalStatus.SUPERSEDED) } }
            proposals[proposal.id] = proposal
        }

        override fun find(id: String): Proposal? = proposals[id]

        override fun pendingFor(targetKey: String): Proposal? =
            proposals.values.firstOrNull { it.targetKey == targetKey && it.status == ProposalStatus.PENDING }

        override fun lastRejectedFor(targetKey: String): Proposal? =
            proposals.values.filter { it.targetKey == targetKey && it.status == ProposalStatus.REJECTED }.maxByOrNull { it.decidedAt!! }

        override fun page(
            filter: ProposalFilter,
            after: ProposalCursor?,
            limit: Int,
        ): List<Proposal> =
            proposals.values
                .filter { filter.status == null || it.status == filter.status }
                .filter { filter.type == null || it.payload.type == filter.type }
                .filter { filter.proposedBy == null || filter.proposedBy in setOf(it.proposedBy, it.sourceSystem) }
                .sortedWith(compareBy({ it.createdAt }, { it.id }))
                .filter { after == null || it.createdAt > after.createdAt || (it.createdAt == after.createdAt && it.id > after.id) }
                .take(limit)

        override fun decide(decided: Proposal): Boolean {
            val pending = proposals[decided.id]?.status == ProposalStatus.PENDING
            if (pending) proposals[decided.id] = decided
            return pending
        }

        override fun counts(staleBefore: Instant): ProposalCounts {
            val pending = proposals.values.filter { it.status == ProposalStatus.PENDING }
            return ProposalCounts(pending.size.toLong(), pending.count { it.createdAt < staleBefore }.toLong())
        }
    }
}
