package com.repodatagraph.application.proposals

import com.repodatagraph.application.PropertyValidator
import com.repodatagraph.domain.exception.EdgeNotAllowedException
import com.repodatagraph.domain.exception.EdgeValidationException
import com.repodatagraph.domain.exception.NodeTypeNotFoundException
import com.repodatagraph.domain.exception.NodeValidationException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.ProposalValidationException
import com.repodatagraph.domain.exception.SelfEdgeException
import com.repodatagraph.domain.exception.UnknownEdgeTypeException
import com.repodatagraph.domain.identity.DerivedProperties
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalPayload
import com.repodatagraph.domain.model.ProposalSubmission
import com.repodatagraph.domain.model.TargetKey
import com.repodatagraph.domain.ontology.EdgeTypeDef
import com.repodatagraph.domain.ontology.IdentityResolver
import com.repodatagraph.domain.ontology.OntologyRegistry
import org.springframework.stereotype.Component

/** A proposal that passed validation: the fact it asserts, what it is about, and its ends or its node. */
data class ValidatedProposal(
    val kind: ProposalKind,
    val payload: ProposalPayload,
    val targetKey: String,
    val from: NodeKey? = null,
    val to: NodeKey? = null,
    val node: NodeKey? = null,
)

/**
 * Refuses a proposal for exactly the reasons a direct write would be refused (#74, FR2) - the same
 * property rules, the same endpoint rules, the same exceptions, so the same 400 and 404 bodies - and
 * for what is wrong with the proposal itself: a kind that is neither node nor edge, a confidence that
 * claims certainty, unbounded evidence, a missing end, a type that is the graph's own record.
 */
@Component
class ProposalValidator(
    private val registry: OntologyRegistry,
    private val identityResolver: IdentityResolver,
    private val derivedProperties: DerivedProperties,
    private val propertyValidator: PropertyValidator,
) {
    fun validate(submission: ProposalSubmission): ValidatedProposal {
        val kind = ProposalKind.fromWireName(submission.kind)
        val errors = proposalErrors(submission, kind)
        if (errors.isNotEmpty()) throw ProposalValidationException(errors)
        val type = submission.type!!
        return when (kind!!) {
            ProposalKind.NODE -> node(type, submission.props)
            ProposalKind.EDGE -> edge(type, submission)
        }
    }

    /** What is wrong with the proposal as a proposal, before the fact it asserts is looked at. */
    private fun proposalErrors(
        submission: ProposalSubmission,
        kind: ProposalKind?,
    ): List<PropertyError> =
        buildList {
            if (kind == null) add(PropertyError("kind", "must be node or edge"))
            if (submission.confidence?.takeIf { it in 0.0..MAX_CONFIDENCE } == null) {
                add(PropertyError("confidence", "must be between 0.0 and $MAX_CONFIDENCE: a proposal is not certain"))
            }
            if (submission.evidence.size > MAX_EVIDENCE || submission.evidence.any { it.length > MAX_EVIDENCE_LENGTH }) {
                add(PropertyError("evidence", "at most $MAX_EVIDENCE entries of at most $MAX_EVIDENCE_LENGTH characters each"))
            }
            if ((submission.rationale?.length ?: 0) > MAX_RATIONALE_LENGTH) {
                add(PropertyError("rationale", "at most $MAX_RATIONALE_LENGTH characters"))
            }
            if (submission.type.isNullOrBlank()) add(PropertyError("payload.type", "is required"))
            if (kind == ProposalKind.EDGE) {
                endError("payload.fromId", submission.fromId)?.let(::add)
                endError("payload.toId", submission.toId)?.let(::add)
            }
        }

    private fun endError(
        field: String,
        id: String?,
    ): PropertyError? =
        when {
            id.isNullOrBlank() -> PropertyError(field, "is required for an edge")
            runCatching { NodeKey.parse(id) }.isFailure -> PropertyError(field, "is not a node id of the form Type:key")
            else -> null
        }

    private fun node(
        type: String,
        props: Map<String, Any?>,
    ): ValidatedProposal {
        val nodeType = registry.nodeType(type)?.takeUnless { it.meta } ?: refuseType(type)
        // As the node API does: identity filled in from what it derives from, then the registry's rules.
        val expanded = derivedProperties.expand(type, props)
        val errors = propertyValidator.validate(nodeType, expanded)
        if (errors.isNotEmpty()) throw NodeValidationException(errors)
        val key = identityResolver.keyFor(type, expanded)
        return ValidatedProposal(
            kind = ProposalKind.NODE,
            payload = ProposalPayload(type, expanded),
            targetKey = TargetKey.node(key),
            node = key,
        )
    }

    private fun edge(
        type: String,
        submission: ProposalSubmission,
    ): ValidatedProposal {
        val edgeType = registry.edgeType(type)?.takeIf(::proposable) ?: refuseEdgeType(type)
        val from = NodeKey.parse(submission.fromId!!)
        val to = NodeKey.parse(submission.toId!!)
        requireJoinable(edgeType, from, to)
        val errors = propertyValidator.validate(edgeType.properties, submission.props)
        if (errors.isNotEmpty()) throw EdgeValidationException(errors)
        return ValidatedProposal(
            kind = ProposalKind.EDGE,
            payload = ProposalPayload(edgeType.name, submission.props, from.id, to.id),
            targetKey = TargetKey.edge(edgeType.name, from, to),
            from = from,
            to = to,
        )
    }

    /** Refused as the edge API refuses them: an edge to itself, or between types the ontology does not join. */
    private fun requireJoinable(
        edgeType: EdgeTypeDef,
        from: NodeKey,
        to: NodeKey,
    ) {
        if (from == to) throw SelfEdgeException(from.id)
        if (edgeType.connects(from.type, to.type)) return
        throw EdgeNotAllowedException(
            type = edgeType.name,
            from = from.type,
            to = to.type,
            allowed = edgeType.from.flatMap { start -> edgeType.to.map { end -> start to end } },
        )
    }

    /** An undeclared edge type is the edge API's 400; one that touches the graph's own records is not proposed. */
    private fun refuseEdgeType(type: String): Nothing =
        if (registry.edgeType(type) == null) throw UnknownEdgeTypeException(type) else throw notProposable(type)

    /** An undeclared type is the node API's 404; one of the graph's own records is not proposed. */
    private fun refuseType(type: String): Nothing =
        if (registry.nodeType(type) == null) throw NodeTypeNotFoundException(type) else throw notProposable(type)

    /** An edge joining only the software the graph models; one that touches its own records is not proposed. */
    private fun proposable(edgeType: EdgeTypeDef): Boolean =
        (edgeType.from + edgeType.to).none { end -> registry.nodeType(end)?.meta == true }

    private fun notProposable(type: String) =
        ProposalValidationException(listOf(PropertyError("payload.type", "$type is the graph's own record and is not proposed")))

    companion object {
        /** A proposal is never certain: certainty is a person's word, given by accepting it. */
        const val MAX_CONFIDENCE = 0.99
        const val MAX_EVIDENCE = 20
        const val MAX_EVIDENCE_LENGTH = 500
        const val MAX_RATIONALE_LENGTH = 2000
    }
}
