package com.repodatagraph.domain.exception

import com.repodatagraph.domain.model.RunStatus

/**
 * What is wrong with a run, a decision or a ledger read's parameters (#78): a missing goal, an
 * unknown kind, a rationale over its bound. Answered 400 with `{errors}`, the body a refused write has.
 */
class LedgerValidationException(
    val errors: List<PropertyError>,
) : RuntimeException("invalid: " + errors.joinToString { "${it.field} ${it.message}" })

/** A decision's target or citations name nodes the graph does not hold; [missing] lists each id. */
class LedgerNodesNotFoundException(
    val missing: List<String>,
) : RuntimeException("nodes not found: ${missing.joinToString()}")

/** No run has this id. */
class RunNotFoundException(
    val id: String,
) : RuntimeException("run not found: $id")

/** The run was started by another key; only the key that started it may write to it. */
class RunNotOwnedException(
    val id: String,
) : RuntimeException("not your run: $id")

/** The run has finished, as [status]; nothing more is recorded in it. */
class RunFinishedException(
    val id: String,
    val status: RunStatus,
) : RuntimeException("run $id is ${status.wireName}")

/**
 * The caller is not an agent or a service (#78 FR2): a person is not an agent run. The policy
 * refuses this first (`agents.ledger`); the ledger refuses it again so no other path writes one.
 */
class NotAnAgentException(
    val kind: String,
) : RuntimeException("a $kind is not an agent run")
