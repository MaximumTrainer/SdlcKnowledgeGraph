package com.repodatagraph.adapter.`in`.security

import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder

/**
 * How many nodes the policy withheld from the current request (#31 FR4): [PolicyReads] adds every
 * node its filter hid, wherever in the request it ran, and the agent query API reports the total as
 * `truncatedByPolicy` without asking the policy again. Kept on the request, so it dies with it.
 */
object PolicyTally {
    private const val ATTRIBUTE = "com.repodatagraph.policy.withheld"

    /** Counts [withheld] more against the current request; outside a request, nothing. */
    fun add(withheld: Int) {
        if (withheld <= 0) return
        val attributes = RequestContextHolder.getRequestAttributes() ?: return
        val current = attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST) as? Int ?: 0
        attributes.setAttribute(ATTRIBUTE, current + withheld, RequestAttributes.SCOPE_REQUEST)
    }

    /** How many nodes the policy withheld from [request] so far. */
    fun of(request: HttpServletRequest): Int = request.getAttribute(ATTRIBUTE) as? Int ?: 0
}
