package com.repodatagraph.domain.exception

import com.repodatagraph.domain.model.ProposalStatus

/**
 * What is wrong with a proposal itself rather than with the fact it proposes (#74): its kind, its
 * confidence, its evidence, a missing end, a type that may not be proposed, a rejection without a
 * reason. Answered 400 with `{errors}`, the body a refused write has.
 */
class ProposalValidationException(
    val errors: List<PropertyError>,
) : RuntimeException("invalid proposal: " + errors.joinToString { "${it.field} ${it.message}" })

/** A pending proposal of the same fact is already in the queue; [existingId] names it. */
class ProposalExistsException(
    val existingId: String,
) : RuntimeException("a pending proposal of this fact exists: $existingId")

/** The graph already holds the fact as proposed; [id] names it. */
class FactAlreadyAssertedException(
    val id: String,
) : RuntimeException("already asserted: $id")

/** A curator rejected this fact inside the tombstone's TTL, for [reason]; new evidence and force may reopen it. */
class PreviouslyRejectedException(
    val proposalId: String,
    val reason: String?,
) : RuntimeException("previously rejected as $proposalId: ${reason.orEmpty()}")

/** No proposal has this id, or none the caller may see. */
class ProposalNotFoundException(
    val id: String,
) : RuntimeException("proposal not found: $id")

/** A proposal is decided once; this one already is, [status]. */
class ProposalDecidedException(
    val id: String,
    val status: ProposalStatus,
) : RuntimeException("proposal $id is already ${status.wireName}")

/**
 * The graph can no longer take an accepted proposal as it stands - an end was deleted since it was
 * proposed - so nothing is written and it stays pending.
 */
class ProposalCannotApplyException(
    val errors: List<PropertyError>,
) : RuntimeException("cannot apply: " + errors.joinToString { "${it.field} ${it.message}" })
