package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.JsonNode

/**
 * One REST request a tool call stands for (#97 FR-2, ADR-0021): the method, the path under the API,
 * the query parameters and the JSON body, if any.
 */
data class ApiCall(
    val method: String,
    val path: String,
    val query: Map<String, String> = emptyMap(),
    val body: Any? = null,
)

/**
 * The API's answer to an [ApiCall]: its status and its body, as the API wrote them, JSON parsed and
 * anything else (a Markdown context pack, #79) as text, and its headers, the first value of each.
 */
data class ApiAnswer(
    val status: Int,
    val body: JsonNode,
    val headers: Map<String, String> = emptyMap(),
) {
    val ok: Boolean get() = status in SUCCESS

    private companion object {
        val SUCCESS = 200..299
    }
}

/**
 * Who made a tool call: the credentials it came with, which every request it stands for carries
 * again, and who the API took it to be, for the rate limit and the audit.
 */
data class McpCaller(
    val authorization: String?,
    val subject: String,
    val kind: String,
    val requestId: String?,
    val remote: String?,
    /** The roles the caller's token carries; null where it carries no roles claim (#74: a tool may need one). */
    val roles: List<String>? = null,
    /** The agent run the host set on the session with `X-Sdlc-Run-Id` (#78), which the run tools default to. */
    val runId: String? = null,
) {
    /** The rate limiter's key: the subject, or for the anonymous reader the address it came from. */
    val limiterKey: String get() = if (kind == "anonymous") "anonymous@${remote.orEmpty()}" else "$kind:$subject"
}

/** Makes an [ApiCall] as a caller ([LoopbackGraphApi] in the application). */
fun interface GraphApi {
    fun call(
        call: ApiCall,
        caller: McpCaller,
    ): ApiAnswer
}
