package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.rest.dto.WorkItemStatusResponse
import com.repodatagraph.domain.port.`in`.WorkItemStatusUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * A work item's state in each environment (#89, FR5), as the derived lifecycle events would leave it,
 * for a consumer reconciling the events it missed. Named by its URI in a query parameter, as for
 * where it is live (#85). A missing uri is a 400 naming it, a work item the graph does not hold a 404.
 */
@RestController
@RequestMapping("/api/v1/work-items")
@Tag(name = "Change Lineage", description = "Which deployments carry which work items")
class WorkItemStatusController(
    private val useCase: WorkItemStatusUseCase,
) {
    @GetMapping("/status")
    @Operation(
        summary = "A work item's state in each environment: live, regressed, never_deployed or unknown",
        description =
            "uri is the ExternalWorkItem's URI exactly as written. For each environment a deployment of an artifact family " +
                "that has carried the work item reached, the state its latest successful deployment there leaves it in, " +
                "with that deployment and the changes carrying it. Where families disagree, regressed wins over live, " +
                "live over unknown, and unknown over never_deployed. The same comparison the lifecycle events are derived by.",
    )
    fun status(
        @RequestParam(required = false) uri: String?,
    ): ResponseEntity<WorkItemStatusResponse> = ResponseEntity.ok(WorkItemStatusResponse.from(useCase.statusOf(uri)))
}
