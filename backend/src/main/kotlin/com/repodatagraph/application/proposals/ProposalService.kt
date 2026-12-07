package com.repodatagraph.application.proposals

import com.repodatagraph.application.agents.OutcomeHook
import com.repodatagraph.domain.exception.FactAlreadyAssertedException
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.exception.PreviouslyRejectedException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.ProposalCannotApplyException
import com.repodatagraph.domain.exception.ProposalDecidedException
import com.repodatagraph.domain.exception.ProposalExistsException
import com.repodatagraph.domain.exception.ProposalNotFoundException
import com.repodatagraph.domain.exception.ProposalValidationException
import com.repodatagraph.domain.model.AppliedFact
import com.repodatagraph.domain.model.Asserted
import com.repodatagraph.domain.model.AuditEvent
import com.repodatagraph.domain.model.CandidateQuery
import com.repodatagraph.domain.model.CandidateStatus
import com.repodatagraph.domain.model.DecisionRefMatcher
import com.repodatagraph.domain.model.GraphNode
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalCursor
import com.repodatagraph.domain.model.ProposalDecision
import com.repodatagraph.domain.model.ProposalFilter
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalListQuery
import com.repodatagraph.domain.model.ProposalPage
import com.repodatagraph.domain.model.ProposalRules
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.model.ProposalSubmission
import com.repodatagraph.domain.model.ProposalVerdict
import com.repodatagraph.domain.model.Provenance
import com.repodatagraph.domain.policy.FilterItem
import com.repodatagraph.domain.policy.FilterRequest
import com.repodatagraph.domain.port.`in`.LinkUseCase
import com.repodatagraph.domain.port.`in`.ProposalUseCase
import com.repodatagraph.domain.port.out.CurrentPrincipal
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.domain.port.out.FactStorePort
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.domain.port.out.ProposalStore
import com.repodatagraph.observability.LogEvents
import com.repodatagraph.observability.ProposalMetrics
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.util.UUID

/**
 * The review queue (#74, ADR-0025).
 *
 * A proposal is validated as the direct write of its fact would be, judged against the queue - a
 * pending proposal of the same fact, a rejection inside its TTL, the fact as the graph holds it - and
 * kept pending, attributed to its proposer as an inference at the confidence it gave. Accepting it
 * writes the fact as the decider's own word, `manual` at full confidence, and records the decision on
 * the change feed and in the audit trail; rejecting it keeps the reason, which the next proposal of
 * the same fact is told. Auto-acceptance, where an operator turned it on, writes the fact as the
 * proposer's inference, so landing without a person never launders a guess into certainty.
 *
 * What the reader may not see is not in their queue: a proposal is shown only when every type it
 * names is one the policy lets them read.
 */
@Suppress("LongParameterList", "TooManyFunctions") // The queue's ports, and one function per rule.
class ProposalService(
    private val validator: ProposalValidator,
    private val applier: ProposalApplier,
    private val store: ProposalStore,
    private val graphStore: GraphStore,
    private val subjects: CurrentSubject,
    private val principals: CurrentPrincipal,
    private val policy: PolicyDecisionPoint,
    private val audit: FactStorePort,
    private val links: LinkUseCase,
    private val settings: ProposalSettings,
    private val metrics: ProposalMetrics,
    private val clock: Clock,
    private val ids: () -> String = { UUID.randomUUID().toString() },
    /** Offered each decided proposal, to link one that names an agent decision to it as its outcome (#78). */
    private val outcomes: OutcomeHook = OutcomeHook.NONE,
) : ProposalUseCase {
    override fun propose(submission: ProposalSubmission): Proposal {
        val subject = subjects.current()
        val kindName = submission.kind ?: "unknown"
        val valid =
            runCatching { validator.validate(submission) }
                .onFailure { metrics.outcome(kindName, subject.kind.wireName, "invalid") }
                .getOrThrow()
        val now = clock.instant()
        val verdict =
            ProposalRules.verdict(
                pending = store.pendingFor(valid.targetKey),
                rejected = store.lastRejectedFor(valid.targetKey),
                asserted = asserted(valid),
                evidence = submission.evidence,
                force = submission.force,
                now = now,
                ttl = settings.rejectionTtl,
            )
        val create =
            when (verdict) {
                is ProposalVerdict.Create -> verdict
                is ProposalVerdict.Exists -> refused(valid, subject.id, subject.kind.wireName, ProposalExistsException(verdict.existingId))
                is ProposalVerdict.PreviouslyRejected ->
                    refused(valid, subject.id, subject.kind.wireName, PreviouslyRejectedException(verdict.proposalId, verdict.reason))
                is ProposalVerdict.AlreadyAsserted ->
                    refused(valid, subject.id, subject.kind.wireName, FactAlreadyAssertedException(verdict.id))
            }
        val proposal =
            Proposal(
                id = ids(),
                kind = valid.kind,
                payload = valid.payload.copy(op = create.op),
                status = ProposalStatus.PENDING,
                targetKey = valid.targetKey,
                proposedBy = subject.id,
                proposedByKind = subject.kind.wireName,
                confidence = submission.confidence!!,
                rationale = submission.rationale?.trim()?.ifBlank { null },
                evidence = submission.evidence,
                createdAt = now,
                decisionRef = DecisionRefMatcher.of(submission.decisionRef),
                supersedes = create.supersedes,
                warnings = warnings(valid),
            )
        store.create(proposal)
        if (settings.autoAccept.applies(proposal)) autoAccept(proposal)?.let { return it }
        LogEvents.proposalSubmitted(proposal.id, proposal.targetKey, proposal.proposer, PENDING)
        metrics.outcome(proposal.kind.wireName, proposal.proposedByKind, PENDING)
        return proposal
    }

    override fun list(query: ProposalListQuery): ProposalPage {
        if (query.limit !in 1..ProposalListQuery.MAX_LIMIT) {
            throw InvalidQueryParameterException("limit", "limit must be between 1 and ${ProposalListQuery.MAX_LIMIT}")
        }
        val status =
            query.status?.let {
                ProposalStatus.fromWireName(it)
                    ?: throw InvalidQueryParameterException(
                        "status",
                        "status must be one of ${ProposalStatus.entries.map { s ->
                            s.wireName
                        }}",
                    )
            }
        if (query.type == CandidateProposals.TYPE) return candidates(query, status)
        val after = query.cursor?.let(ProposalCursor::decode)
        val rows = store.page(ProposalFilter(status, query.type, query.proposedBy), after, query.limit + 1)
        val page = rows.take(query.limit)
        val next = if (rows.size > query.limit) page.last().let { ProposalCursor(it.createdAt, it.id).encode() } else null
        return ProposalPage(visible(page), next)
    }

    override fun get(id: String): Proposal {
        val found = if (CandidateProposals.isCandidate(id)) candidate(id) else store.find(id)
        return found?.let { visible(listOf(it)).singleOrNull() } ?: throw ProposalNotFoundException(id)
    }

    override fun accept(id: String): ProposalDecision {
        if (CandidateProposals.isCandidate(id)) return acceptCandidate(id)
        val proposal = pending(id)
        val principal = principals.current()
        val now = clock.instant()
        val applied = applier.apply(proposal, Provenance.manual(now, principal))
        val decided = decide(proposal.copy(status = ProposalStatus.ACCEPTED, decidedAt = now, decidedBy = principal.subject))
        recordDecision(decided, ACCEPTED, principal.subject, subjects.current().kind.wireName)
        return ProposalDecision(decided, applied)
    }

    override fun reject(
        id: String,
        reason: String?,
    ): Proposal {
        val why = reason?.trim().orEmpty()
        if (why.isEmpty() || why.length > MAX_REASON_LENGTH) {
            throw ProposalValidationException(
                listOf(PropertyError("reason", "a rejection needs a reason of at most $MAX_REASON_LENGTH characters")),
            )
        }
        val principal = principals.current()
        val now = clock.instant()
        val decided =
            if (CandidateProposals.isCandidate(id)) {
                links.reject(CandidateProposals.candidateId(id)).let(CandidateProposals::proposal).copy(
                    status = ProposalStatus.REJECTED,
                    decidedAt = now,
                    decidedBy = principal.subject,
                    reason = why,
                )
            } else {
                decide(pending(id).copy(status = ProposalStatus.REJECTED, decidedAt = now, decidedBy = principal.subject, reason = why))
            }
        recordDecision(decided, REJECTED, principal.subject, subjects.current().kind.wireName)
        return decided
    }

    /** Counts the pending and stale proposals for the gauges, at startup and then every interval. */
    @Scheduled(fixedDelayString = "\${proposals.count-interval:PT1M}")
    fun refreshCounts() {
        runCatching { store.counts(clock.instant().minus(settings.staleAfter)) }.onSuccess(metrics::counts)
    }

    /** Lands [proposal] without a curator, or answers null when it must wait for one after all. */
    private fun autoAccept(proposal: Proposal): Proposal? {
        val now = clock.instant()
        // The proposer's inference at the confidence it gave, not a person's word: nobody looked.
        val inferred =
            Provenance
                .stated(proposal.sourceSystem, now, principals.current())
                .copy(confidence = proposal.confidence, inferred = true)
        // An end not written yet makes it wait for a curator, who may accept it once it is.
        val applied =
            runCatching { applier.apply(proposal, inferred) }
                .getOrElse { if (it is ProposalCannotApplyException) null else throw it }
        val decided = proposal.copy(status = ProposalStatus.ACCEPTED, decidedAt = now, decidedBy = AUTO)
        return decided.takeIf { applied != null && store.decide(it) }?.also {
            recordDecision(it, AUTO_ACCEPTED, AUTO, proposal.proposedByKind, applied)
        }
    }

    private fun acceptCandidate(id: String): ProposalDecision {
        val principal = principals.current()
        val owner = links.accept(CandidateProposals.candidateId(id))
        val decided = CandidateProposals.accepted(id, owner, principal.subject, clock.instant())
        recordDecision(decided, ACCEPTED, principal.subject, subjects.current().kind.wireName)
        return ProposalDecision(decided, CandidateProposals.applied(owner))
    }

    private fun candidates(
        query: ProposalListQuery,
        status: ProposalStatus?,
    ): ProposalPage {
        val number = CandidateProposals.page(query.cursor)
        if (!CandidateProposals.proposedBy(query.proposedBy)) return ProposalPage(emptyList())
        val page = links.candidates(CandidateProposals.query(status, number, query.limit))
        val more = (number + 1).toLong() * query.limit < page.totalElements
        return ProposalPage(
            visible(page.items.map(CandidateProposals::proposal)),
            if (more) CandidateProposals.cursor(number + 1) else null,
        )
    }

    /** A candidate by its queue id, looked for page by page: the link engine reads them only as lists. */
    private fun candidate(id: String): Proposal? {
        val wanted = CandidateProposals.candidateId(id)
        var number = 0
        while (true) {
            val page = links.candidates(CandidateQuery(CandidateStatus.entries.toSet(), page = number, size = CandidateQuery.MAX_SIZE))
            page.items.firstOrNull { it.id == wanted }?.let { return CandidateProposals.proposal(it) }
            if (page.items.isEmpty() || (number + 1).toLong() * CandidateQuery.MAX_SIZE >= page.totalElements) return null
            number++
        }
    }

    private fun pending(id: String): Proposal {
        val proposal = get(id)
        if (proposal.status != ProposalStatus.PENDING) throw ProposalDecidedException(id, proposal.status)
        return proposal
    }

    /** Records [decided] if it is still pending; a decision another request made first wins. */
    private fun decide(decided: Proposal): Proposal {
        if (!store.decide(decided)) throw ProposalDecidedException(decided.id, store.find(decided.id)?.status ?: decided.status)
        return decided
    }

    private fun recordDecision(
        decided: Proposal,
        outcome: String,
        by: String,
        subjectKind: String,
        applied: AppliedFact? = null,
    ) {
        LogEvents.proposalDecided(decided.id, decided.targetKey, outcome, by)
        metrics.outcome(decided.kind.wireName, decided.proposedByKind, outcome)
        val event = if (decided.status == ProposalStatus.REJECTED) "proposal.rejected" else "proposal.accepted"
        val details =
            mapOf(
                "proposalId" to decided.id,
                "targetKey" to decided.targetKey,
                "proposedBy" to decided.proposer,
                "subjectKind" to subjectKind,
            ) + listOfNotNull(applied?.id?.let { "applied" to it }) + listOfNotNull(decided.reason?.let { "reason" to it })
        // The audit trail is best effort, as every write's is: a fact store that is down does not undo the decision.
        runCatching { audit.recordEvent(AuditEvent(ids(), event, actor = by, timestamp = clock.instant(), details = details)) }
        decided.decisionRef?.let { ref ->
            val at = decided.decidedAt ?: clock.instant()
            val props = mapOf("status" to decided.status.wireName, DECISION_REF to ref)
            outcomes.afterWrite(GraphNode(NodeKey(PROPOSAL, decided.id), props, Provenance.stated(decided.sourceSystem, at, null)))
        }
    }

    /** Logs and counts a proposal the queue refused, then throws [refusal]. */
    private fun refused(
        valid: ValidatedProposal,
        proposedBy: String,
        proposedByKind: String,
        refusal: RuntimeException,
    ): Nothing {
        val outcome =
            when (refusal) {
                is ProposalExistsException -> "duplicate"
                is PreviouslyRejectedException -> "previously_rejected"
                else -> "already_asserted"
            }
        LogEvents.proposalSubmitted("-", valid.targetKey, "$proposedByKind:$proposedBy", outcome)
        metrics.outcome(valid.kind.wireName, proposedByKind, outcome)
        throw refusal
    }

    /** The fact as the graph holds it, and whether the proposal would change it. */
    private fun asserted(valid: ValidatedProposal): Asserted? {
        val props = valid.payload.props
        val held =
            when (valid.kind) {
                ProposalKind.EDGE -> graphStore.findEdge(valid.payload.type, valid.from!!, valid.to!!)?.props
                ProposalKind.NODE -> graphStore.findNode(valid.node!!)?.props
            } ?: return null
        return Asserted(valid.targetKey, changes = props.any { (name, value) -> !same(held[name], value) })
    }

    /** What the graph lacks for the proposal to land: an end not written yet is a warning, not a refusal. */
    private fun warnings(valid: ValidatedProposal): List<String> =
        listOfNotNull(
            valid.from?.takeIf { graphStore.findNode(it) == null }?.let { "fromId not found" },
            valid.to?.takeIf { graphStore.findNode(it) == null }?.let { "toId not found" },
        )

    /** Shows a proposal only where the policy lets the reader see every type it names. */
    private fun visible(proposals: List<Proposal>): List<Proposal> {
        if (proposals.isEmpty()) return proposals
        val items = proposals.flatMap { proposal -> typesOf(proposal).map { FilterItem("${proposal.id}|$it", it) } }
        val result = policy.filter(FilterRequest(subjects.current(), items))
        return proposals.filter { proposal -> typesOf(proposal).all { result.visible("${proposal.id}|$it") } }
    }

    private fun typesOf(proposal: Proposal): Set<String> =
        when (proposal.kind) {
            ProposalKind.NODE -> setOf(proposal.payload.type)
            ProposalKind.EDGE -> listOfNotNull(proposal.payload.fromId, proposal.payload.toId).map { NodeKey.parse(it).type }.toSet()
        }

    private fun same(
        held: Any?,
        proposed: Any?,
    ): Boolean =
        when {
            held is Number && proposed is Number -> held.toDouble() == proposed.toDouble()
            held is Collection<*> && proposed is Collection<*> -> held.toList() == proposed.toList()
            else -> held == proposed
        }

    private companion object {
        const val PENDING = "pending"
        const val ACCEPTED = "accepted"
        const val AUTO_ACCEPTED = "auto_accepted"
        const val REJECTED = "rejected"
        const val AUTO = "auto"
        const val MAX_REASON_LENGTH = 1000
        const val PROPOSAL = "Proposal"
        const val DECISION_REF = "decisionRef"
    }
}
