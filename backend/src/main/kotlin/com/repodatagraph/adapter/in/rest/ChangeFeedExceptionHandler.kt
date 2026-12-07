package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.CursorExpiredException
import com.repodatagraph.domain.exception.InvalidSubscriptionException
import com.repodatagraph.domain.exception.SubscriptionNotFoundException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** The change feed's refusals (#76): an expired cursor, a subscription refused or not found. */
@RestControllerAdvice
class ChangeFeedExceptionHandler {
    /** 410, with where the log now begins, so the client resyncs rather than carries on with a hole. */
    @ExceptionHandler(CursorExpiredException::class)
    fun onCursorExpired(exception: CursorExpiredException): ResponseEntity<Map<String, Any>> =
        ResponseEntity
            .status(HttpStatus.GONE)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("error" to "cursor expired", "cursor" to exception.cursor, "oldestSequence" to exception.oldestSequence))

    @ExceptionHandler(InvalidSubscriptionException::class)
    fun onInvalidSubscription(exception: InvalidSubscriptionException): ResponseEntity<Map<String, Any>> =
        ResponseEntity.badRequest().body(mapOf("error" to "invalid subscription", "details" to exception.problems))

    @ExceptionHandler(SubscriptionNotFoundException::class)
    fun onSubscriptionNotFound(exception: SubscriptionNotFoundException): ResponseEntity<Map<String, Any>> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to "subscription not found", "id" to exception.id))
}
