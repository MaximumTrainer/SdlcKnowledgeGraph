package com.repodatagraph.adapter.`in`.agent

import jakarta.servlet.http.HttpServletRequest

/**
 * The address a request came from, for the rate limit of a caller with no name of its own: the
 * anonymous reader (#31 FR5). Behind the web interface's proxy every request comes from the proxy, so
 * the last `X-Forwarded-For` entry - the one the proxy itself appended, which a client cannot forge
 * through it - is the client's; without the header, the connection's own address.
 */
object ClientAddress {
    fun of(request: HttpServletRequest): String =
        request
            .getHeader("X-Forwarded-For")
            ?.split(',')
            ?.lastOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: request.remoteAddr
}
