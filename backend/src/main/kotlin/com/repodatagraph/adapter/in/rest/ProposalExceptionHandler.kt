package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.FactAlreadyAssertedException
import com.repodatagraph.domain.exception.PreviouslyRejectedException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.ProposalCannotApplyException
import com.repodatagraph.domain.exception.ProposalDecidedException
import com.repodatagraph.domain.exception.ProposalExistsException
import com.repodatagraph.domain.exception.ProposalNotFoundException
import com.repodatagraph.domain.exception.ProposalValidationException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/**
 * The review queue's refusals (#74). A refused proposal's fact is answered by the node and edge
 * handlers, as its direct write would be; these are about the proposal itself.
 */
@RestControllerAdvice
class ProposalExceptionHandler {
    @ExceptionHandler(ProposalValidationException::class)
    fun onInvalid(exception: ProposalValidationException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.badRequest().body(mapOf("errors" to errors(exception.errors)))

    @ExceptionHandler(ProposalExistsException::class)
    fun onExists(exception: ProposalExistsException): ResponseEntity<Map<String, Any?>> =
        conflict(mapOf("error" to "proposal exists", "existingId" to exception.existingId))

    @ExceptionHandler(FactAlreadyAssertedException::class)
    fun onAsserted(exception: FactAlreadyAssertedException): ResponseEntity<Map<String, Any?>> =
        conflict(mapOf("error" to "already asserted", "id" to exception.id))

    @ExceptionHandler(PreviouslyRejectedException::class)
    fun onRejected(exception: PreviouslyRejectedException): ResponseEntity<Map<String, Any?>> =
        conflict(mapOf("error" to "previously rejected", "proposalId" to exception.proposalId, "reason" to exception.reason))

    @ExceptionHandler(ProposalNotFoundException::class)
    fun onNotFound(exception: ProposalNotFoundException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to "proposal not found", "id" to exception.id))

    @ExceptionHandler(ProposalCannotApplyException::class)
    fun onCannotApply(exception: ProposalCannotApplyException): ResponseEntity<Map<String, Any?>> =
        conflict(mapOf("error" to "cannot apply", "errors" to errors(exception.errors)))

    @ExceptionHandler(ProposalDecidedException::class)
    fun onDecided(exception: ProposalDecidedException): ResponseEntity<Map<String, Any?>> =
        conflict(mapOf("error" to "proposal decided", "id" to exception.id, "status" to exception.status.wireName))

    private fun conflict(body: Map<String, Any?>): ResponseEntity<Map<String, Any?>> = ResponseEntity.status(HttpStatus.CONFLICT).body(body)

    private fun errors(errors: List<PropertyError>) = errors.map { mapOf("field" to it.field, "message" to it.message) }
}
