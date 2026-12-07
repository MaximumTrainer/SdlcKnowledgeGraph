package com.repodatagraph.adapter.`in`.graphql.agent

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.adapter.`in`.agent.AgentQueryAudit
import com.repodatagraph.adapter.`in`.agent.AgentQueryEvent
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.`in`.agent.ClientAddress
import com.repodatagraph.adapter.`in`.security.PolicySubjects
import com.repodatagraph.adapter.`in`.security.PolicyTally
import com.repodatagraph.adapter.out.policy.WasmPolicyDecisionPoint
import com.repodatagraph.config.AgentProperties
import com.repodatagraph.config.PolicyProperties
import com.repodatagraph.domain.model.ConsultedIds
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
import com.repodatagraph.domain.port.`in`.SourceFreshnessUseCase
import com.repodatagraph.domain.port.out.ChangeLog
import com.repodatagraph.domain.port.out.PolicyDecisionPoint
import com.repodatagraph.observability.LogEvents
import com.repodatagraph.observability.RequestIdFilter
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.graphql.ExecutionGraphQlService
import org.springframework.graphql.support.DefaultExecutionGraphQlRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID

/**
 * `POST /graphql/agent` (#31 FR1 to FR6, FR10, ADR-0021): the agent query API. It runs only the
 * persisted queries ([PersistedQueries]), addressed by hash or name, or by the Apollo APQ extension:
 *
 * ```
 * {"id": "<sha256 or name>", "variables": {...}}
 * {"extensions": {"persistedQuery": {"version": 1, "sha256Hash": "<sha256>"}}, "variables": {...}}
 * ```
 *
 * The gate has already put the persisted document to the policy as a GraphQL query on the agent API
 * ([com.repodatagraph.adapter.in.security.ScopeGate]); the resolvers filter and redact what it reads
 * as they do on `/graphql`. Here it is bounded - its depth and complexity before it runs, its lists
 * after - rate limited per caller, recorded, and answered with `extensions.meta`: which query it was,
 * which policy revision decided it, how fresh each source is, what the policy and the limit cut, and the
 * change log's latest sequence (#76).
 */
@RestController
@Tag(name = "Agents", description = "The agent query API and the MCP server's discovery")
@Suppress("LongParameterList")
class AgentGraphQlController(
    private val queries: PersistedQueries,
    private val graphQl: ExecutionGraphQlService,
    private val freshness: SourceFreshnessUseCase,
    private val limiter: AgentRateLimiter,
    private val properties: AgentProperties,
    private val audit: AgentQueryAudit,
    private val objectMapper: ObjectMapper,
    private val policyProperties: PolicyProperties = PolicyProperties(),
    private val policy: PolicyDecisionPoint = WasmPolicyDecisionPoint.classpathDefault(),
    private val changeLog: ChangeLog? = null,
    private val ledger: AgentLedgerUseCase? = null,
) {
    @PostMapping(PATH, consumes = [MediaType.APPLICATION_JSON_VALUE], produces = [MediaType.APPLICATION_JSON_VALUE])
    @Operation(
        summary = "Run a persisted GraphQL query, by its id or name, as an agent",
        description =
            "Only the queries GET /api/v1/agent/queries lists. The answer is GraphQL's, with extensions.meta naming the " +
                "query, the policy revision, each source's lag in seconds and how many results the policy and the limit cut.",
    )
    fun run(
        @RequestBody body: JsonNode,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> {
        val started = System.nanoTime()
        val subject = PolicySubjects.of(SecurityContextHolder.getContext().authentication, policyProperties)
        val caller = Caller(subject.id, subject.kind.wireName, request.getHeader(RequestIdFilter.HEADER))

        val reference = referenceIn(body)
        val query = reference?.let(queries::find)
        val refusal =
            when {
                reference == null -> refusal(HttpStatus.BAD_REQUEST, "persisted_query_required", REQUIRED_REASON)
                query == null -> refusal(HttpStatus.NOT_FOUND, "persisted_query_not_found", "no persisted query is $reference")
                else -> bounds(query) ?: rateLimited(subject.kind, subject.id, request)
            }
        if (refusal != null) {
            record(caller, query, refusal.statusCode.value(), started)
            return refusal
        }
        checkNotNull(query)
        // Inside a run (#78 FR3): the run must be the caller's own and still open, or nothing is read.
        val runId = request.getHeader(RUN_HEADER)?.trim()?.ifBlank { null }
        if (runId != null) ledger?.openRun(runId)

        val variables =
            body
                .path("variables")
                .takeIf { it.isObject }
                ?.let { objectMapper.convertValue(it, VARIABLES) }
                .orEmpty()
        val execution =
            DefaultExecutionGraphQlRequest(
                query.document,
                query.name,
                variables,
                null,
                caller.requestId ?: UUID.randomUUID().toString(),
                request.locale,
            )
        val response = checkNotNull(graphQl.execute(execution).block()) { "the GraphQL service answered nothing" }
        val answer = LinkedHashMap(response.toMap())
        val cut = Cut(properties.maxResults)
        answer["data"] = cut.apply(answer["data"])
        @Suppress("UNCHECKED_CAST")
        val extensions = LinkedHashMap((answer["extensions"] as? Map<String, Any?>).orEmpty())
        extensions["meta"] = meta(query, PolicyTally.of(request), cut.count)
        answer["extensions"] = extensions
        record(caller, query, if (response.errors.isEmpty()) HttpStatus.OK.value() else ERRORED, started)
        if (runId != null) consulted(runId, answer["data"], query.name)
        return ResponseEntity.ok(answer)
    }

    /** What the answer named, recorded as consulted by the run; the answer stands whatever the ledger makes of it. */
    private fun consulted(
        runId: String,
        data: Any?,
        name: String,
    ) {
        val ids = ConsultedIds.of(data)
        if (ids.isEmpty()) return
        runCatching { ledger?.consulted(runId, ids, name) }
            .onFailure { LogEvents.agentConsultedFailed(runId, it.javaClass.simpleName) }
    }

    private fun referenceIn(body: JsonNode): String? =
        body
            .path("id")
            .takeIf { it.isTextual }
            ?.asText()
            ?.takeIf { it.isNotBlank() }
            ?: body
                .path("extensions")
                .path("persistedQuery")
                .path("sha256Hash")
                .takeIf { it.isTextual }
                ?.asText()
                ?.takeIf { it.isNotBlank() }

    private fun bounds(query: PersistedQuery): ResponseEntity<Map<String, Any?>>? =
        when {
            query.depth > properties.maxDepth ->
                refusal(
                    HttpStatus.BAD_REQUEST,
                    "max_depth_exceeded",
                    "${query.name} reaches ${query.depth} deep; at most ${properties.maxDepth}",
                )
            query.complexity > properties.maxComplexity ->
                refusal(
                    HttpStatus.BAD_REQUEST,
                    "max_complexity_exceeded",
                    "${query.name} selects ${query.complexity} fields; at most ${properties.maxComplexity}",
                )
            else -> null
        }

    private fun rateLimited(
        kind: SubjectKind,
        id: String,
        request: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>>? {
        val key = if (kind == SubjectKind.ANONYMOUS) "anonymous@${ClientAddress.of(request)}" else "${kind.wireName}:$id"
        val wait: Duration = limiter.acquire(key) ?: return null
        return ResponseEntity
            .status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, wait.seconds.toString())
            .body(mapOf("error" to "rate_limited", "retryAfterSeconds" to wait.seconds))
    }

    private fun meta(
        query: PersistedQuery,
        withheld: Int,
        cut: Int,
    ): Map<String, Any?> =
        linkedMapOf(
            "persistedQueryId" to query.id,
            "persistedQueryName" to query.name,
            "policyRevision" to runCatching { policy.status().revision }.getOrNull(),
            "freshness" to freshness.lag().associate { it.source to it.lag?.seconds },
            "truncatedByPolicy" to withheld,
            "truncatedByLimit" to cut,
            // The head of the change log (#76, FR11), so an agent following the feed can tell how far
            // behind its cursor is the graph it just read.
            "latestSequence" to changeLog?.let { runCatching { it.head().latestSequence }.getOrNull() },
        )

    private fun record(
        caller: Caller,
        query: PersistedQuery?,
        status: Int,
        started: Long,
    ) = audit.record(
        AgentQueryEvent(
            surface = SURFACE,
            name = query?.name ?: UNKNOWN,
            persistedQueryId = query?.id,
            subject = caller.subject,
            kind = caller.kind,
            outcome = outcomeOf(status),
            durationMs = (System.nanoTime() - started) / NANOS_PER_MILLI,
            requestId = caller.requestId,
        ),
    )

    private fun outcomeOf(status: Int): String =
        when (status) {
            HttpStatus.OK.value() -> "ok"
            ERRORED -> "error"
            HttpStatus.BAD_REQUEST.value() -> "invalid"
            HttpStatus.NOT_FOUND.value() -> "not_found"
            HttpStatus.TOO_MANY_REQUESTS.value() -> "rate_limited"
            else -> "error"
        }

    private fun refusal(
        status: HttpStatus,
        error: String,
        reason: String,
    ): ResponseEntity<Map<String, Any?>> = ResponseEntity.status(status).body(mapOf("error" to error, "reason" to reason))

    private data class Caller(
        val subject: String,
        val kind: String,
        val requestId: String?,
    )

    /** Cuts every list in an answer to [max] items, counting what it left out. */
    private class Cut(
        private val max: Int,
    ) {
        var count = 0

        fun apply(value: Any?): Any? =
            when (value) {
                is Map<*, *> -> value.entries.associate { (key, child) -> key to apply(child) }
                is List<*> -> {
                    if (value.size > max) count += value.size - max
                    value.take(max).map(::apply)
                }
                else -> value
            }
    }

    companion object {
        const val PATH = "/graphql/agent"
        const val RUN_HEADER = "X-Sdlc-Run-Id"
        private const val SURFACE = "graphql"
        private const val ERRORED = -1
        private const val UNKNOWN = "unknown"
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val REQUIRED_REASON =
            "only persisted queries run here: send {\"id\": \"<id or name>\"}, as GET /api/v1/agent/queries lists them"
        private val VARIABLES = object : com.fasterxml.jackson.core.type.TypeReference<Map<String, Any?>>() {}
    }
}
