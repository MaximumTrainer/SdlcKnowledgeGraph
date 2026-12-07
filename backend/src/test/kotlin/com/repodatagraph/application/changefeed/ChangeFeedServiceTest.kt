package com.repodatagraph.application.changefeed

import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.model.ChangeEvent
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeLogHead
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.DerivedFacts
import com.repodatagraph.domain.policy.AgentActionDecision
import com.repodatagraph.domain.policy.AgentFact
import com.repodatagraph.domain.policy.AuthzRequest
import com.repodatagraph.domain.policy.Decision
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.policy.FilterResult
import com.repodatagraph.domain.policy.PolicyStatus
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

/**
 * A page of the change feed (#76, FR2, FR3, FR7): the reader's filters, then the policy as the
 * reader, then the neighbourhood - with the cursor moving past everything read, kept or not, so a
 * client never reads the same withheld event twice and is told how many were withheld.
 */
class ChangeFeedServiceTest {
    private val at = Instant.parse("2026-12-01T10:00:00Z")
    private val copilot = Subject("copilot", SubjectKind.AGENT, roles = listOf("agent-reader"))

    private fun node(
        sequence: Long,
        type: String,
        key: String,
        changed: List<String> = emptyList(),
        op: ChangeOp = ChangeOp.NODE_CREATED,
    ) = ChangeEvent(sequence, at.plusSeconds(sequence), op, type, key, changedProperties = changed, subjectId = "dan", subjectKind = "user")

    private fun edge(
        sequence: Long,
        from: String,
        to: String,
    ) = ChangeEvent(
        sequence,
        at.plusSeconds(sequence),
        ChangeOp.EDGE_CREATED,
        from.substringBefore(':'),
        from.substringAfter(':'),
        edge = ChangedEdge("OWNED_BY", from, to),
        subjectId = "dan",
        subjectKind = "user",
    )

    /** The log as a list, every page of it read the way the store reads it. */
    private class ListLog(
        val events: MutableList<ChangeEvent>,
        var oldest: Long = 1,
    ) : ChangeLog {
        var reads = 0

        override fun head() = ChangeLogHead(events.maxOfOrNull { it.sequence } ?: 0, oldest)

        override fun after(
            sequence: Long,
            limit: Int,
        ): List<ChangeEvent> {
            reads++
            return events.filter { it.sequence > sequence }.sortedBy { it.sequence }.take(limit)
        }

        override fun firstAtOrAfter(instant: Instant): Long? = events.firstOrNull { !it.occurredAt.isBefore(instant) }?.sequence

        override fun trim(before: Instant): Long = 0
    }

    /** A policy hiding [hidden] types and redacting [redacted] properties of [redactedType]. */
    private class Policy(
        val hidden: Set<String> = emptySet(),
        val redactedType: String = "",
        val redacted: List<String> = emptyList(),
    ) : PolicyDecisionPoint {
        val asked = mutableListOf<FilterRequest>()

        override fun filter(request: FilterRequest): FilterResult {
            asked += request
            val (denied, allowed) = request.items.partition { it.type in hidden }
            return FilterResult(allowed.associate { it.id to if (it.type == redactedType) redacted else emptyList() }, denied.map { it.id })
        }

        override fun decide(request: AuthzRequest): Decision = error("not asked")

        override fun agentAction(
            action: String,
            subject: Subject,
            facts: List<AgentFact>,
        ): AgentActionDecision = error("not asked")

        override fun status(): PolicyStatus = error("not asked")
    }

    private fun service(
        log: ChangeLog,
        policy: PolicyDecisionPoint = Policy(),
        neighbourhoods: NeighbourhoodResolver = NeighbourhoodResolver { _, _ -> Neighbourhood(emptySet(), truncated = false) },
        maxScan: Int = 10_000,
    ) = ChangeFeedService(log, policy, neighbourhoods, maxScan)

    @Test
    fun `a page is the events after the cursor, in order, with the cursor to ask from next`() {
        val log = ListLog((1L..5).map { node(it, "Team", "t$it") }.toMutableList())

        val page = service(log).page(copilot, ChangeQuery(cursor = 2, limit = 2))

        assertEquals(listOf(3L, 4L), page.items.map { it.sequence })
        assertEquals(4, page.nextCursor)
        assertEquals(5, page.latestSequence)
        assertEquals(1, page.oldestSequence)
        assertEquals(0, page.truncatedByPolicy)
    }

    @Test
    fun `at the head, the next cursor is where the page started`() {
        val log = ListLog((1L..3).map { node(it, "Team", "t$it") }.toMutableList())

        val page = service(log).page(copilot, ChangeQuery(cursor = 3))

        assertEquals(emptyList<ChangeEvent>(), page.items)
        assertEquals(3, page.nextCursor)
    }

    @Test
    fun `events the policy withholds are counted, not shown, and the cursor moves past them`() {
        val log = ListLog(mutableListOf(node(1, "Team", "a"), node(2, "ServicePrincipal", "sentinel"), node(3, "Team", "b")))
        val policy = Policy(hidden = setOf("ServicePrincipal"))

        val page = service(log, policy).page(copilot, ChangeQuery(cursor = 0))

        assertEquals(listOf("a", "b"), page.items.map { it.targetKey })
        assertEquals(1, page.truncatedByPolicy)
        assertEquals(3, page.nextCursor)
        assertEquals(copilot, policy.asked.single().subject)
    }

    @Test
    fun `an edge is shown only when both its ends are a type the reader may see`() {
        val log = ListLog(mutableListOf(edge(1, "Team:platform", "ServicePrincipal:sentinel"), edge(2, "Repository:r", "Team:platform")))

        val page = service(log, Policy(hidden = setOf("ServicePrincipal"))).page(copilot, ChangeQuery(cursor = 0))

        assertEquals(listOf(2L), page.items.map { it.sequence })
        assertEquals(1, page.truncatedByPolicy)
    }

    @Test
    fun `a property the reader may not see is not named as changed either`() {
        val log = ListLog(mutableListOf(node(1, "Team", "platform", changed = listOf("email", "name"), op = ChangeOp.NODE_UPDATED)))

        val page = service(log, Policy(redactedType = "Team", redacted = listOf("email"))).page(copilot, ChangeQuery(cursor = 0))

        assertEquals(listOf("name"), page.items.single().changedProperties)
    }

    @Test
    fun `the reader's filters apply before the policy and before the limit`() {
        val log =
            ListLog(mutableListOf(node(1, "Team", "a"), node(2, "Repository", "r1"), node(3, "Team", "b"), node(4, "Repository", "r2")))

        val page = service(log).page(copilot, ChangeQuery(cursor = 0, limit = 1, filters = ChangeFilters(types = setOf("Repository"))))

        assertEquals(listOf("r1"), page.items.map { it.targetKey })
        assertEquals(2, page.nextCursor, "the cursor stops at the last event it read, so r2 is next")
    }

    @Test
    fun `a page reads on past filtered-out events until it is full or the log ends`() {
        val events = (1L..250).map { node(it, "Team", "t$it") } + node(251, "Repository", "r")
        val log = ListLog(events.toMutableList())

        val page = service(log).page(copilot, ChangeQuery(cursor = 0, limit = 10, filters = ChangeFilters(types = setOf("Repository"))))

        assertEquals(listOf("r"), page.items.map { it.targetKey })
        assertEquals(251, page.nextCursor)
        assertTrue(log.reads > 1, "read in more than one batch")
    }

    @Test
    fun `a page stops reading at the scan limit, and says where it got to`() {
        val log = ListLog((1L..500).map { node(it, "Team", "t$it") }.toMutableList())

        val page = service(log, maxScan = 200).page(copilot, ChangeQuery(cursor = 0, filters = ChangeFilters(types = setOf("Repository"))))

        assertEquals(emptyList<ChangeEvent>(), page.items)
        assertEquals(200, page.nextCursor)
    }

    @Test
    fun `an expired cursor is refused`() {
        val log = ListLog((100L..120).map { node(it, "Team", "t$it") }.toMutableList(), oldest = 100)

        assertThrows<CursorExpiredException> { service(log).page(copilot, ChangeQuery(cursor = 50)) }
    }

    @Test
    fun `a neighbourhood keeps events on the node and around it, and an edge touching it`() {
        val log =
            ListLog(
                mutableListOf(
                    node(1, "Service", "api"),
                    node(2, "Repository", "near"),
                    node(3, "Repository", "far"),
                    edge(4, "Service:api", "Team:platform"),
                ),
            )
        val resolver =
            NeighbourhoodResolver { root, depth ->
                Neighbourhood(
                    if (root == "Service:api" &&
                        depth == 1
                    ) {
                        setOf("Repository:near")
                    } else {
                        emptySet()
                    },
                    false,
                )
            }

        val page =
            service(
                log,
                neighbourhoods = resolver,
            ).page(copilot, ChangeQuery(cursor = 0, filters = ChangeFilters(nodeId = "Service:api", depth = 1)))

        assertEquals(listOf(1L, 2L, 4L), page.items.map { it.sequence })
        assertTrue(page.items.none { it.filterTruncated })
    }

    @Test
    fun `a neighbourhood cut short by its limit lets an event through, marked, rather than dropping it`() {
        val log = ListLog(mutableListOf(node(1, "Repository", "unknown")))
        val resolver = NeighbourhoodResolver { _, _ -> Neighbourhood(setOf("Repository:near"), truncated = true) }

        val page =
            service(
                log,
                neighbourhoods = resolver,
            ).page(copilot, ChangeQuery(cursor = 0, filters = ChangeFilters(nodeId = "Service:api", depth = 2)))

        assertEquals(true, page.items.single().filterTruncated)
    }

    @Test
    fun `a stream resumes after its cursor, or at the head when it names none`() {
        val log = ListLog((1L..5).map { node(it, "Team", "t$it") }.toMutableList())

        assertEquals(2, service(log).resume(ChangeQuery(cursor = 2)))
        assertEquals(5, service(log).resume(ChangeQuery()))
        assertEquals(2, service(log).resume(ChangeQuery(since = at.plusSeconds(3))))
    }

    private fun derived(
        sequence: Long,
        op: ChangeOp,
        workItems: List<String> = emptyList(),
    ): ChangeEvent {
        val aboutDeployment = op == ChangeOp.DEPLOYMENT_FAILED
        return ChangeEvent(
            sequence,
            at,
            op,
            if (aboutDeployment) "Deployment" else "ExternalWorkItem",
            if (aboutDeployment) "d1" else "chorus://task/01JABC",
            subjectId = "system",
            subjectKind = "system",
            derived =
                DerivedFacts(
                    eventId = "id-$sequence",
                    deploymentId = "Deployment:d1",
                    environmentKey = "production",
                    environmentTier = "production",
                    status = if (aboutDeployment) "FAILED" else "SUCCESS",
                    deployedAt = at,
                    workItemUri = if (aboutDeployment) null else "chorus://task/01JABC",
                    changeSha = if (aboutDeployment) null else "a1b2c3",
                    workItems = workItems,
                    lineage = "known",
                ),
        )
    }

    /** A policy hiding the nodes with [hiddenIds]. */
    private class HidingIds(
        val hiddenIds: Set<String>,
    ) : PolicyDecisionPoint by Policy() {
        override fun filter(request: FilterRequest): FilterResult {
            val (denied, allowed) = request.items.partition { it.id in hiddenIds }
            return FilterResult(allowed.associate { it.id to emptyList() }, denied.map { it.id })
        }
    }

    @Test
    fun `a work item's event is shown only to a reader who may see both the work item and the deployment (#89)`() {
        val log = ListLog(mutableListOf(derived(1, ChangeOp.WORK_ITEM_LIVE)))

        val hiddenDeployment = service(log, HidingIds(setOf("Deployment:d1"))).page(copilot, ChangeQuery(cursor = 0))
        val shown = service(log, HidingIds(emptySet())).page(copilot, ChangeQuery(cursor = 0))

        assertEquals(emptyList<ChangeEvent>(), hiddenDeployment.items)
        assertEquals(1, hiddenDeployment.truncatedByPolicy)
        assertEquals(1, shown.items.size)
    }

    @Test
    fun `a failed deployment names only the work items the reader may see (#89)`() {
        val failed = derived(1, ChangeOp.DEPLOYMENT_FAILED, workItems = listOf("chorus://task/A", "chorus://task/B"))
        val log = ListLog(mutableListOf(failed))

        val page = service(log, HidingIds(setOf("ExternalWorkItem:chorus://task/B"))).page(copilot, ChangeQuery(cursor = 0))

        assertEquals(
            listOf("chorus://task/A"),
            page.items
                .single()
                .derived
                ?.workItems,
        )
    }
}
