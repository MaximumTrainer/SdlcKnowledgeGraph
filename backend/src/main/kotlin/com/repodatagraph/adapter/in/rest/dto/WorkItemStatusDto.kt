package com.repodatagraph.adapter.`in`.rest.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.repodatagraph.domain.model.EnvironmentStatus
import com.repodatagraph.domain.model.WorkItemStatus
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

/** `GET /api/v1/work-items/status` (#89, FR5): the work item and its state in each environment. */
data class WorkItemStatusResponse(
    val workItem: WorkItemRef,
    @field:Schema(description = "Most critical environment first, then by key; empty when no deployment has reached it")
    val environments: List<EnvironmentStatusDto>,
) {
    companion object {
        fun from(status: WorkItemStatus) =
            WorkItemStatusResponse(
                workItem = WorkItemRef.from(status.workItem),
                environments = status.environments.map(EnvironmentStatusDto::from),
            )
    }
}

/** A work item's state in one environment, with the deployment that decided it and the changes carrying it there. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class EnvironmentStatusDto(
    val environment: EnvironmentRef,
    @field:Schema(allowableValues = ["live", "regressed", "never_deployed", "unknown"])
    val state: String,
    @field:Schema(description = "The latest successful deployment there of a family that carries the work item")
    val deploymentId: String?,
    val deployedAt: Instant?,
    @field:Schema(description = "The shas of the changes carrying the work item there")
    @field:JsonInclude(JsonInclude.Include.ALWAYS)
    val changes: List<String>,
) {
    companion object {
        fun from(status: EnvironmentStatus) =
            EnvironmentStatusDto(
                environment = EnvironmentRef("$ENVIRONMENT:${status.environmentKey}", status.environmentKey, status.tier.wire),
                state = status.state.wire,
                deploymentId = status.deploymentId,
                deployedAt = status.deployedAt,
                changes = status.changeShas,
            )

        private const val ENVIRONMENT = "Environment"
    }
}
