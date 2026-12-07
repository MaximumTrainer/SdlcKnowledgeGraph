package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.LedgerNodesNotFoundException
import com.repodatagraph.domain.exception.LedgerValidationException
import com.repodatagraph.domain.exception.NotAnAgentException
import com.repodatagraph.domain.exception.RunFinishedException
import com.repodatagraph.domain.exception.RunNotFoundException
import com.repodatagraph.domain.exception.RunNotOwnedException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** The ledger's refusals (#78): a person recording, an invalid run or decision, someone else's run, a finished one. */
@RestControllerAdvice
class AgentLedgerExceptionHandler {
    @ExceptionHandler(NotAnAgentException::class)
    fun onNotAnAgent(): ResponseEntity<Map<String, Any?>> =
        status(
            HttpStatus.FORBIDDEN,
            mapOf("error" to "policy denied", "policy" to POLICY, "reason" to "only an agent or a service records runs and decisions"),
        )

    @ExceptionHandler(LedgerValidationException::class)
    fun onInvalid(exception: LedgerValidationException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.badRequest().body(mapOf("errors" to exception.errors.map { mapOf("field" to it.field, "message" to it.message) }))

    @ExceptionHandler(LedgerNodesNotFoundException::class)
    fun onMissing(exception: LedgerNodesNotFoundException): ResponseEntity<Map<String, Any?>> =
        status(HttpStatus.NOT_FOUND, mapOf("error" to "nodes not found", "missing" to exception.missing))

    @ExceptionHandler(RunNotFoundException::class)
    fun onNotFound(exception: RunNotFoundException): ResponseEntity<Map<String, Any?>> =
        status(HttpStatus.NOT_FOUND, mapOf("error" to "run not found", "id" to exception.id))

    @ExceptionHandler(RunNotOwnedException::class)
    fun onNotOwned(exception: RunNotOwnedException): ResponseEntity<Map<String, Any?>> =
        status(HttpStatus.FORBIDDEN, mapOf("error" to "not your run", "id" to exception.id))

    @ExceptionHandler(RunFinishedException::class)
    fun onFinished(exception: RunFinishedException): ResponseEntity<Map<String, Any?>> =
        status(HttpStatus.CONFLICT, mapOf("error" to "run finished", "id" to exception.id, "status" to exception.status.wireName))

    private fun status(
        status: HttpStatus,
        body: Map<String, Any?>,
    ): ResponseEntity<Map<String, Any?>> = ResponseEntity.status(status).body(body)

    private companion object {
        const val POLICY = "agents.ledger"
    }
}
