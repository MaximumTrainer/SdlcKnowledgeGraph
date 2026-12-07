package com.repodatagraph.eval

import com.fasterxml.jackson.databind.JsonNode
import java.time.Clock

/** What a question was answered with: GraphQL's `data`, or why there is none. */
data class QueryResponse(
    val data: JsonNode? = null,
    val error: String? = null,
)

/**
 * The application the harness evaluates (#32 FR2): where fixtures are seeded, agents registered and
 * questions asked. The suite's is the application booted on Testcontainers Neo4j, asked over HTTP the
 * way an agent asks it; a unit test's is a fake.
 */
interface EvalTarget {
    /** Empties the graph of everything but what the application keeps for itself, then writes [graph]. */
    fun seed(graph: SeedGraph)

    /** Registers each agent or service in [subjects] as a service principal, so its key is let in. */
    fun register(subjects: Set<EvalSubject>)

    /** Asks [question]'s persisted query, as its subject. */
    fun ask(question: Question): QueryResponse
}

/** Which build a run evaluated. */
data class RunMetadata(
    val gitSha: String,
    val ontologyVersion: String,
    val policyRevision: String,
)

/**
 * Runs the golden questions and scores them (#32).
 *
 * Questions are grouped by the fixtures they name; each group gets a graph seeded with exactly its
 * fixtures, so a question's answer depends on nothing another question needed. Each question is asked
 * once to warm the path, then once timed, so latency measures the query and not the first call's
 * class loading. The report holds every question's scores, the macro averages per query type and
 * overall, and every failure: a question or type below its threshold, a forbidden node returned, and,
 * when a baseline is given, a regression beyond the tolerance.
 */
class EvalRunner(
    private val target: EvalTarget,
    private val fixtures: (String) -> Fixture,
    private val loader: FixtureLoader = FixtureLoader(),
    private val scorer: Scorer = Scorer(),
    private val thresholds: ThresholdEvaluator = ThresholdEvaluator(ThresholdConfig()),
    private val clock: Clock = Clock.systemUTC(),
    private val ticker: () -> Long = System::nanoTime,
) {
    fun run(
        questions: List<Question>,
        metadata: RunMetadata,
        baseline: Baseline? = null,
        comparator: BaselineComparator = BaselineComparator(),
    ): EvalReport {
        val runAt = clock.instant().toString()
        val results =
            questions
                .groupBy { it.fixtures }
                .flatMap { (names, group) -> runGroup(names, group) }
                .sortedBy { it.question.id }
                .map { it.copy(failures = thresholds.evaluate(it)) }

        val byType = results.groupBy { it.question.query }.toSortedMap().mapValues { Scorer.aggregate(it.value) }
        val overall = Scorer.aggregate(results)
        val questionFailures = results.flatMap { it.failures }
        val typeFailures = byType.flatMap { (type, aggregate) -> thresholds.evaluate(type, aggregate) }
        val report =
            EvalReport(
                runAt = runAt,
                gitSha = metadata.gitSha,
                ontologyVersion = metadata.ontologyVersion,
                policyRevision = metadata.policyRevision,
                overall = overall,
                byType = byType,
                questions = results,
                failures = questionFailures + typeFailures,
            )
        val regressions = baseline?.let { comparator.compare(report, it) }.orEmpty()
        return report.copy(failures = report.failures + regressions)
    }

    private fun runGroup(
        names: List<String>,
        group: List<Question>,
    ): List<QuestionResult> {
        target.seed(loader.graph(names.map(fixtures)))
        target.register(group.map { it.subject }.filterNot { it.isPerson }.toSet())
        return group.map(::ask)
    }

    private fun ask(question: Question): QuestionResult {
        target.ask(question)
        val started = ticker()
        val response = target.ask(question)
        val latencyMs = (ticker() - started) / NANOS_PER_MILLI
        val data = response.data
        return if (response.error != null || data == null) {
            scorer.unanswered(question, latencyMs, response.error ?: "no data")
        } else {
            scorer.score(question, AnswerExtractor.extract(question.query, data), latencyMs)
        }
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
