package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.`in`.agent.ClientAddress
import com.repodatagraph.adapter.`in`.rest.dto.ContextPackRequest
import com.repodatagraph.adapter.`in`.rest.dto.ContextPackResponse
import com.repodatagraph.adapter.out.render.JsonRenderer
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.RenderedPack
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
import com.repodatagraph.domain.port.`in`.ContextPackUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.observability.ContextPackMetrics
import com.repodatagraph.observability.LogEvents
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * The bounded subgraph a task needs (#96), and the same cut to a budget of tokens, bytes or nodes and
 * written for a prompt (#79, docs/adr/0022).
 *
 * A POST like `/api/v1/impact`, for a structured body rather than a write: it reads only, so it needs
 * `graph:read` ([ReadsOverPost][com.repodatagraph.config.ReadsOverPost]) and a read-only instance
 * answers it. The policy filters it node by node, as it does a neighbourhood (ADR-0020). A field
 * missing or out of bounds is a 400 naming it (`{error, field}`), and a start or an anchor the graph
 * does not hold a 404 naming each one missing.
 *
 * The body is the pack in the format asked for, JSON unless another is named, so a caller of #96 reads
 * what it read before. The manifest is in the body of JSON and JSON-LD, and always in the
 * `X-Sdlc-Context-Manifest` header (base64 JSON) with what changes with the moment: the sources' lag,
 * when it was made and the SHA-256 of the body. An agent or an anonymous caller is held to the agent
 * rate limit, as on `/mcp`.
 */
@RestController
@Tag(name = "Graph Queries", description = "Engineering knowledge graph queries")
class ContextPackController(
    private val useCase: ContextPackUseCase,
    private val metrics: ContextPackMetrics? = null,
    private val limiter: AgentRateLimiter? = null,
    private val subjects: CurrentSubject? = null,
    private val ledger: AgentLedgerUseCase? = null,
) {
    @PostMapping("/api/v1/context-pack")
    @Operation(
        summary = "Context pack: the bounded subgraph a task needs, cut to a budget and written for a prompt",
        description =
            "Either walks the named template (templates.yaml; listed by GET /api/v1/ontology) from startId, as #96, " +
                "ranked by distance, path confidence, impact score (scoring version 1) and id; or takes the union of " +
                "each anchor's neighbourhood within depth hops, ranked by relevance (0.4/(1+distance) + 0.3*confidence " +
                "+ 0.1*recency + 0.2*typeWeight, anchors first). Nodes the caller may not see are left out before " +
                "ranking and properties redacted. The ranked nodes are packed until the budget (nodes, estimated " +
                "tokens or bytes of the rendered body) is spent, and written as markdown, jsonld or json (the default), " +
                "each node cited n1, n2, ... and each edge e1, e2, ... The manifest says what was left out and why. " +
                "The same request on the same graph is the same bytes. `asOf` reads the graph as it was then.",
    )
    @ApiResponse(
        responseCode = "200",
        description = "The pack in the format asked for",
        headers = [
            Header(
                name = MANIFEST_HEADER,
                description = "The manifest as base64 JSON, with the sources' lag, generatedAt and the body's packHash",
                schema = Schema(type = "string"),
            ),
        ],
        content = [
            Content(mediaType = "application/json", schema = Schema(implementation = ContextPackResponse::class)),
            Content(mediaType = "text/markdown", schema = Schema(type = "string")),
            Content(mediaType = "application/ld+json", schema = Schema(type = "object")),
        ],
    )
    fun contextPack(
        @RequestBody request: ContextPackRequest,
        http: HttpServletRequest,
    ): ResponseEntity<Any> {
        val pack = PackRequest.of(request.fields())
        rateLimited(http)?.let { return it }
        // Inside a run (#78, ADR-0022): the run must be the caller's own and open, and its citations are consulted.
        val runId = http.getHeader(RUN_HEADER)?.trim()?.ifBlank { null }
        if (runId != null) ledger?.openRun(runId)
        val rendered = useCase.render(pack)
        metrics?.record(rendered)
        if (runId != null) consulted(runId, rendered)
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType("${rendered.format.mediaType};charset=UTF-8"))
            .header(MANIFEST_HEADER, header(rendered))
            .body(rendered.body)
    }

    /** The nodes a pack cites as `[nN]`, recorded as consulted by the run; the pack stands whatever the ledger makes of it. */
    private fun consulted(
        runId: String,
        rendered: RenderedPack,
    ) {
        val ids =
            rendered.manifest.citations.values
                .filter { it.type == null }
                .map { it.id }
        if (ids.isEmpty()) return
        runCatching { ledger?.consulted(runId, ids, QUERY) }
            .onFailure { LogEvents.agentConsultedFailed(runId, it.javaClass.simpleName) }
    }

    /** An agent or anonymous caller past its rate: 429 with when to retry. A person or a service is not limited here. */
    private fun rateLimited(http: HttpServletRequest): ResponseEntity<Any>? {
        val wait = limiterKey(http)?.let { limiter?.acquire(it) }
        return wait?.let {
            ResponseEntity
                .status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, it.seconds.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("error" to "rate_limited", "retryAfterSeconds" to it.seconds))
        }
    }

    /** The limiter's key, as `/mcp` keys it: the agent, or the address an anonymous caller came from. */
    private fun limiterKey(http: HttpServletRequest): String? {
        // A test slice may mock the subject without saying who it is.
        val subject: Subject? = subjects?.current()
        return when (subject?.kind) {
            SubjectKind.AGENT -> "$LIMIT_KEY:${subject.kind.wireName}:${subject.id}"
            SubjectKind.ANONYMOUS -> "$LIMIT_KEY:anonymous@${ClientAddress.of(http)}"
            else -> null
        }
    }

    /**
     * The manifest as the header carries it. A JSON or JSON-LD body holds the citations, so the header
     * leaves them out; a Markdown pack's header holds them unless they would make it larger than
     * [MAX_HEADER] bytes, which a proxy in front of the API may refuse. Then it says it left them out.
     */
    private fun header(rendered: RenderedPack): String {
        val manifest = rendered.manifest.toMap().toMutableMap()
        if (rendered.format != PackFormat.MARKDOWN) manifest.remove(CITATIONS)
        val full = encode(manifest)
        if (full.length <= MAX_HEADER) return full
        manifest.remove(CITATIONS)
        manifest[CITATIONS_OMITTED] = true
        return encode(manifest)
    }

    private fun encode(manifest: Map<String, Any?>): String =
        Base64.getEncoder().encodeToString(JsonRenderer.MAPPER.writeValueAsString(manifest).toByteArray(StandardCharsets.UTF_8))

    companion object {
        const val MANIFEST_HEADER = "X-Sdlc-Context-Manifest"
        private const val LIMIT_KEY = "context-pack"
        private const val RUN_HEADER = "X-Sdlc-Run-Id"
        private const val QUERY = "context_pack"
        private const val CITATIONS = "citations"
        private const val CITATIONS_OMITTED = "citationsOmitted"

        /** The most the manifest header may take: within nginx's and Tomcat's response header buffers as configured. */
        const val MAX_HEADER = 32 * 1024
    }
}
