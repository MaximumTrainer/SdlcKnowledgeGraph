package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.rest.dto.NodePageResponse
import com.repodatagraph.adapter.`in`.rest.dto.NodeResponse
import com.repodatagraph.application.freshness.FactFreshness
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.port.`in`.NodeLookupUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Finding a node without knowing its key (#97 FR-2, #31 FR7): the reads behind the MCP tools
 * `resolve_node` and `find_node`, open to every client. Both answer the node API's own shapes, so the
 * policy filters and redacts them as it does a node read.
 */
@RestController
@Tag(name = "Nodes", description = "Ontology-driven CRUD for every declared node type")
class NodeLookupController(
    private val lookup: NodeLookupUseCase,
    private val freshness: FactFreshness,
) {
    @GetMapping("/api/v1/resolve")
    @Operation(
        summary = "Resolve an identifier in any form a system writes it to the one node it names",
        description =
            "A node id (Type:key), a git remote (git@host:org/repo.git, https://...), a cloud ARN, a ServiceNow sys_id or " +
                "number, or a bare key. 404 when nothing resolves to it.",
    )
    fun resolve(
        @RequestParam(required = false) identifier: String?,
    ): NodeResponse {
        val text = identifier?.trim().orEmpty()
        if (text.isEmpty()) throw InvalidQueryParameterException("identifier", "identifier is required")
        val node = lookup.resolve(text) ?: throw NothingResolves()
        return NodeResponse.from(node, freshness)
    }

    /** Nothing in the graph is named by the identifier asked about. */
    class NothingResolves : RuntimeException("nothing resolves to the identifier")

    @ExceptionHandler(NothingResolves::class)
    fun onNothingResolves(exception: NothingResolves): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to exception.message.orEmpty()))

    @GetMapping("/api/v1/search")
    @Operation(
        summary = "Search nodes by part of their name or key, nearest match first",
        description = "Case-insensitive. type narrows it to one node type. limit 1..$MAX_LIMIT (default $DEFAULT_LIMIT).",
    )
    fun search(
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(defaultValue = "$DEFAULT_LIMIT") limit: Int,
    ): ResponseEntity<NodePageResponse> {
        val text = q?.trim().orEmpty()
        if (text.isEmpty()) throw InvalidQueryParameterException("q", "q is required")
        if (limit !in 1..MAX_LIMIT) throw InvalidQueryParameterException("limit", "limit must be between 1 and $MAX_LIMIT, was $limit")
        val found = lookup.search(text, type?.ifBlank { null }, limit)
        return ResponseEntity.ok(NodePageResponse(found.map { NodeResponse.from(it, freshness) }, null))
    }

    private companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 50
    }
}
