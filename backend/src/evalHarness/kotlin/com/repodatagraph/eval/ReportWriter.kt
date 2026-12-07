package com.repodatagraph.eval

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Writes a run's report (#32 FR5): `report.json` for a program, which the API stores and serves
 * (FR8), and `report.md` for a person, with each score's change since the baseline.
 *
 * Scores are rounded to four places, so a report and the baseline written from it read the same on
 * every machine.
 */
@Suppress("TooManyFunctions") // One per part of each report.
class ReportWriter(
    private val objectMapper: ObjectMapper = ObjectMapper(),
) {
    fun json(report: EvalReport): ObjectNode {
        val root = objectMapper.createObjectNode()
        root.put("runAt", report.runAt)
        root.put("gitSha", report.gitSha)
        root.put("ontologyVersion", report.ontologyVersion)
        root.put("policyRevision", report.policyRevision)
        root.put("passed", report.passed)
        root.set<JsonNode>("overall", aggregate(report.overall))
        val byType = root.putObject("byType")
        report.byType.toSortedMap().forEach { (type, aggregate) -> byType.set<JsonNode>(type, aggregate(aggregate)) }
        val questions = root.putArray("questions")
        report.questions.forEach { questions.add(question(it)) }
        val failures = root.putArray("failures")
        report.failures.forEach { failures.add(failure(it)) }
        return root
    }

    fun jsonText(report: EvalReport): String = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(json(report)) + "\n"

    fun markdown(
        report: EvalReport,
        baseline: Baseline = Baseline(),
    ): String =
        buildString {
            appendLine("# Answer quality")
            appendLine()
            val verdict = if (report.passed) "passed" else "failed"
            appendLine(
                "Run at ${report.runAt} on `${report.gitSha}`, ontology ${report.ontologyVersion}, " +
                    "policy ${report.policyRevision}: **$verdict**.",
            )
            appendLine()
            appendLine("| Scope | Questions | Precision | Recall | F1 | Weighted recall | Edge F1 | p95 ms |")
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
            appendLine(aggregateRow("overall", report.overall, baseline.overall))
            report.byType.toSortedMap().forEach { (type, aggregate) ->
                appendLine(aggregateRow(type, aggregate, baseline.byType[type].orEmpty()))
            }
            appendLine()
            if (report.failures.isNotEmpty()) {
                appendLine("## Failures")
                appendLine()
                report.failures.forEach { appendLine("- ${describe(it)}") }
                appendLine()
            }
            appendLine("## Questions")
            appendLine()
            appendLine("| Question | Type | Precision | Recall | F1 | Edge F1 | ms | Result |")
            appendLine("| --- | --- | ---: | ---: | ---: | ---: | ---: | --- |")
            report.questions.forEach { appendLine(questionRow(it, baseline.questions[it.question.id].orEmpty())) }
        }

    private fun aggregate(aggregate: Aggregate): ObjectNode {
        val node = scores(aggregate.scores)
        node.put(Scores.LATENCY_P95_MS, aggregate.latencyP95Ms)
        node.put("questions", aggregate.questions)
        return node
    }

    private fun scores(scores: Scores): ObjectNode {
        val node = objectMapper.createObjectNode()
        scores.byName().forEach { (metric, value) -> node.put(metric, round(value)) }
        return node
    }

    private fun question(result: QuestionResult): ObjectNode {
        val node = objectMapper.createObjectNode()
        node.put("id", result.question.id)
        node.put("query", result.question.query)
        node.putArray("tags").also { tags -> result.question.tags.forEach(tags::add) }
        node.putObject("subject").also { subject ->
            subject.put("kind", result.question.subject.kind)
            subject.putArray("roles").also { roles ->
                result.question.subject.roles
                    .forEach(roles::add)
            }
        }
        node.put("passed", result.passed)
        node.setAll<JsonNode>(scores(result.scores))
        node.put("latencyMs", result.latencyMs)
        node.putArray("missing").also { list -> result.missing.forEach(list::add) }
        node.putArray("unexpected").also { list -> result.unexpected.forEach(list::add) }
        node.putArray("missingEdges").also { list -> result.missingEdges.forEach { list.add(edge(it)) } }
        node.putArray("unexpectedEdges").also { list -> result.unexpectedEdges.forEach { list.add(edge(it)) } }
        node.putArray("forbiddenHits").also { list -> result.forbiddenHits.forEach(list::add) }
        result.error?.let { node.put("error", it) }
        node.putArray("failures").also { list -> result.failures.forEach { list.add(failure(it)) } }
        return node
    }

    private fun edge(triple: EdgeTriple): ObjectNode =
        objectMapper
            .createObjectNode()
            .put("type", triple.type)
            .put("from", triple.from)
            .put("to", triple.to)

    private fun failure(failure: Failure): ObjectNode {
        val node = objectMapper.createObjectNode().put("reason", failure.reason)
        failure.question?.let { node.put("question", it) }
        failure.type?.let { node.put("type", it) }
        failure.detail?.let { node.put("detail", it) }
        return node
    }

    private fun aggregateRow(
        scope: String,
        aggregate: Aggregate,
        accepted: Map<String, Double>,
    ): String {
        val scores = aggregate.scores
        val cells =
            listOf(
                scope,
                aggregate.questions.toString(),
                cell(scores.precision, accepted[Scores.PRECISION]),
                cell(scores.recall, accepted[Scores.RECALL]),
                cell(scores.f1, accepted[Scores.F1]),
                cell(scores.weightedRecall, accepted[Scores.WEIGHTED_RECALL]),
                scores.edgeF1?.let { cell(it, accepted[Scores.EDGE_F1]) } ?: "n/a",
                aggregate.latencyP95Ms.toString(),
            )
        return cells.joinToString(" | ", "| ", " |")
    }

    private fun questionRow(
        result: QuestionResult,
        accepted: Map<String, Double>,
    ): String {
        val scores = result.scores
        val cells =
            listOf(
                "`${result.question.id}`",
                result.question.query,
                cell(scores.precision, accepted[Scores.PRECISION]),
                cell(scores.recall, accepted[Scores.RECALL]),
                cell(scores.f1, accepted[Scores.F1]),
                scores.edgeF1?.let { cell(it, accepted[Scores.EDGE_F1]) } ?: "n/a",
                result.latencyMs.toString(),
                if (result.passed) "pass" else "**fail**: " + result.failures.joinToString("; ") { describe(it) },
            )
        return cells.joinToString(" | ", "| ", " |")
    }

    /** A score, and its change since the baseline when it changed. */
    private fun cell(
        value: Double,
        accepted: Double?,
    ): String {
        val now = Failure.format(value)
        val delta = accepted?.let { round(value) - it } ?: 0.0
        return if (accepted == null || kotlin.math.abs(delta) < DELTA_SHOWN) now else "$now (${"%+.2f".format(Locale.ROOT, delta)})"
    }

    private fun describe(failure: Failure): String =
        listOfNotNull(failure.question?.let { "`$it`" }, failure.type, failure.reason, failure.detail).joinToString(": ")

    companion object {
        private const val PLACES = 4
        private const val DELTA_SHOWN = 0.005

        fun round(value: Double): Double = BigDecimal.valueOf(value).setScale(PLACES, RoundingMode.HALF_UP).toDouble()
    }
}
