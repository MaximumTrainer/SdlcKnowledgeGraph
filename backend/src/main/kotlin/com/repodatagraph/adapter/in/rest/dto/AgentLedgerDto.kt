package com.repodatagraph.adapter.`in`.rest.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.JsonNode
import com.repodatagraph.domain.model.ActivityItem
import com.repodatagraph.domain.model.AgentActivity
import com.repodatagraph.domain.model.AgentRun
import com.repodatagraph.domain.model.CiteRequest
import com.repodatagraph.domain.model.Decision
import com.repodatagraph.domain.model.DecisionCitation
import com.repodatagraph.domain.model.DecisionEdge
import com.repodatagraph.domain.model.DecisionSubmission
import com.repodatagraph.domain.model.Outcome
import com.repodatagraph.domain.model.RiskAssessment
import com.repodatagraph.domain.model.RunDetail
import com.repodatagraph.domain.model.RunPage
import com.repodatagraph.domain.model.RunStart
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

/** A run as its starter asks for it (#78). */
data class RunRequest(
    @field:Schema(description = "What the run is for, in a sentence", maxLength = 1000)
    val goal: String? = null,
    @field:Schema(description = "Where it runs: github-actions, a laptop, mcp", maxLength = 100)
    val host: String? = null,
    @field:Schema(description = "A link to the run where it ran, such as the workflow run's URL")
    val externalRef: String? = null,
) {
    fun toStart(): RunStart = RunStart(goal, host, externalRef)
}

data class CiteDto(
    val nodeId: String? = null,
    val query: String? = null,
)

/** A decision as an agent records it (#78); `cites` is a list of facts, or `"auto"` for what the run consulted. */
data class DecisionRequest(
    @field:Schema(allowableValues = ["act", "abstain", "propose", "escalate"])
    val kind: String? = null,
    @field:Schema(maxLength = 200)
    val action: String? = null,
    @field:Schema(description = "The id of the node acted on, Type:key")
    val target: String? = null,
    @field:Schema(maxLength = 2000)
    val rationale: String? = null,
    @field:Schema(description = "The facts relied on, [{nodeId, query}], or \"auto\" for what the run's queries answered")
    val cites: JsonNode? = null,
    val citedEdges: List<DecisionEdge>? = null,
    val riskAssessment: RiskAssessment? = null,
) {
    fun toSubmission(): DecisionSubmission {
        val auto = cites?.isTextual == true && cites.asText() == AUTO
        val listed =
            cites
                ?.takeIf { it.isArray }
                ?.map { CiteRequest(it.path("nodeId").textValue(), it.path("query").textValue()) }
                .orEmpty()
        return DecisionSubmission(kind, action, target, rationale, listed, auto, citedEdges.orEmpty(), riskAssessment)
    }

    private companion object {
        const val AUTO = "auto"
    }
}

data class FinishRequest(
    @field:Schema(allowableValues = ["succeeded", "failed", "abandoned"])
    val status: String? = null,
)

/** Node ids an agent's query elsewhere answered, recorded as consulted by its run. */
data class ConsultedRequest(
    val nodeIds: List<String>? = null,
    val query: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class RunResponse(
    val id: String,
    val agentId: String,
    val agentKind: String,
    val actorId: String?,
    val onBehalfOf: String?,
    val goal: String,
    val host: String,
    val externalRef: String?,
    val status: String,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val queryCount: Int,
    val decisionCount: Int,
    val decisions: List<DecisionResponse>? = null,
) {
    companion object {
        fun of(
            run: AgentRun,
            decisions: List<Decision>? = null,
        ): RunResponse =
            RunResponse(
                id = run.id,
                agentId = run.agentId,
                agentKind = run.agentKind,
                actorId = run.actorId,
                onBehalfOf = run.onBehalfOf,
                goal = run.goal,
                host = run.host,
                externalRef = run.externalRef,
                status = run.status.wireName,
                startedAt = run.startedAt,
                finishedAt = run.finishedAt,
                queryCount = run.queryCount,
                decisionCount = run.decisionCount,
                decisions = decisions?.map(DecisionResponse::of),
            )

        fun of(detail: RunDetail): RunResponse = of(detail.run, detail.decisions)
    }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class DecisionCitationResponse(
    val nodeId: String,
    val query: String?,
    val confidenceSeen: Double?,
    val observedAtSeen: Instant?,
    val validToSeen: Instant?,
) {
    companion object {
        fun of(citation: DecisionCitation): DecisionCitationResponse =
            DecisionCitationResponse(
                citation.nodeId,
                citation.query,
                citation.confidenceSeen,
                citation.observedAtSeen,
                citation.validToSeen,
            )
    }
}

data class OutcomeResponse(
    val nodeId: String,
    val outcomeKind: String,
    val observedAt: Instant,
) {
    companion object {
        fun of(outcome: Outcome): OutcomeResponse = OutcomeResponse(outcome.nodeId, outcome.outcomeKind.wireName, outcome.observedAt)
    }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class DecisionResponse(
    val id: String,
    val runId: String,
    val agentId: String,
    val kind: String,
    val action: String,
    val target: String,
    val rationale: String,
    val riskAssessment: RiskAssessment?,
    val decidedAt: Instant,
    val decisionRef: String,
    @field:Schema(description = "The line to paste into a commit message or a pull request body, so the outcome names this decision")
    val trailer: String,
    val cites: List<DecisionCitationResponse>,
    val citedEdges: List<DecisionEdge>,
    val outcomes: List<OutcomeResponse>,
) {
    companion object {
        fun of(decision: Decision): DecisionResponse =
            DecisionResponse(
                id = decision.id,
                runId = decision.runId,
                agentId = decision.agentId,
                kind = decision.kind.wireName,
                action = decision.action,
                target = decision.target,
                rationale = decision.rationale,
                riskAssessment = decision.riskAssessment,
                decidedAt = decision.decidedAt,
                decisionRef = decision.decisionRef,
                trailer = decision.trailer,
                cites = decision.cites.map(DecisionCitationResponse::of),
                citedEdges = decision.citedEdges,
                outcomes = decision.outcomes.map(OutcomeResponse::of),
            )
    }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class RunListResponse(
    val items: List<RunResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun of(page: RunPage): RunListResponse = RunListResponse(page.items.map { RunResponse.of(it) }, page.nextCursor)
    }
}

data class ActivityItemResponse(
    val decision: DecisionResponse,
    val run: RunResponse,
    @field:Schema(description = "How many facts the decision cited, those withheld from the reader included")
    val citedCount: Int,
    val outcomes: List<OutcomeResponse>,
) {
    companion object {
        fun of(item: ActivityItem): ActivityItemResponse =
            ActivityItemResponse(
                DecisionResponse.of(item.decision),
                RunResponse.of(item.run),
                item.citedCount,
                item.outcomes.map(OutcomeResponse::of),
            )
    }
}

data class AgentActivityResponse(
    val items: List<ActivityItemResponse>,
    val truncated: Boolean,
    val truncatedByPolicy: Int,
) {
    companion object {
        fun of(activity: AgentActivity): AgentActivityResponse =
            AgentActivityResponse(activity.items.map(ActivityItemResponse::of), activity.truncated, activity.truncatedByPolicy)
    }
}
