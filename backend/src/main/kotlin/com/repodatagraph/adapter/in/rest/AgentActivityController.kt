package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.adapter.`in`.rest.dto.AgentActivityResponse
import com.repodatagraph.domain.model.ActivityQuery
import com.repodatagraph.domain.port.`in`.AgentLedgerUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** What agents decided about a node (#78 FR5): the node page's Agent activity tab. */
@RestController
@RequestMapping("/api/v1/graph")
@Tag(name = "Agent runs", description = "What agents did, why, on what evidence, and what came of it")
class AgentActivityController(
    private val ledger: AgentLedgerUseCase,
) {
    @GetMapping("/agent-activity")
    @Operation(
        summary = "The decisions that acted on or cited a node, newest first",
        description =
            "depth=1 takes in the decisions about the node's neighbours too. Each comes with its run, how many " +
                "facts it cited and what came of it. A citation the reader may not see is left out and counted in truncatedByPolicy.",
    )
    fun activity(
        @RequestParam(required = false) nodeId: String?,
        @RequestParam(required = false) depth: String?,
        @RequestParam(required = false) since: String?,
        @RequestParam(required = false) limit: String?,
    ): AgentActivityResponse = AgentActivityResponse.of(ledger.activity(ActivityQuery(nodeId, depth, since, limit)))
}
