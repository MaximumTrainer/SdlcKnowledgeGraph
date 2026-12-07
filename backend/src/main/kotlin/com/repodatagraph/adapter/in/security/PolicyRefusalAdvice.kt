package com.repodatagraph.adapter.`in`.security

import com.repodatagraph.domain.exception.PolicyDeniedException
import com.repodatagraph.domain.exception.PolicyUnavailableException
import com.repodatagraph.domain.policy.Decision
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/**
 * A policy that could not be evaluated inside the application (#95, ADR-0020), past the gate - a
 * read being filtered, a source being checked, a question put to `/api/v1/policy` - is answered as
 * the gate answers it ([PolicyRefusal]): `503 policy_unavailable`, whether the request read or wrote.
 */
@RestControllerAdvice
class PolicyRefusalAdvice {
    /** A refusal the application found past the gate (#79): a pack anchored on a node the caller may not see. */
    @ExceptionHandler(PolicyDeniedException::class)
    fun onDenied(exception: PolicyDeniedException): ResponseEntity<Map<String, String>> =
        ResponseEntity
            .status(HttpStatus.FORBIDDEN)
            .body(PolicyRefusal.body(Decision(allow = false, policy = exception.policy, reason = exception.reason)))

    @ExceptionHandler(PolicyUnavailableException::class)
    fun onUnavailable(): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(PolicyRefusal.UNAVAILABLE_BODY)
}
