package com.repodatagraph.eval

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

/**
 * One run of the golden set (#32): the questions, fixtures, thresholds and baseline under [evalDir],
 * asked of [target], reported under [reportDir], and, when asked, published and taken as the new
 * baseline.
 *
 * Layout under [evalDir]: `fixtures/<scenario>.yaml`, `questions/<id>.yaml`, `thresholds.yaml` and
 * `baseline.json` (FR1, FR4, FR6).
 */
class EvalSuite(
    private val evalDir: Path,
    private val reportDir: Path,
    private val target: EvalTarget,
    private val edges: EdgeMatcher,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val questions = QuestionLoader()
    private val writer = ReportWriter()

    /**
     * Runs every question.
     *
     * @param updateBaseline write `baseline.json` from this run instead of comparing with it; a run
     *   below its thresholds is never taken as the baseline
     * @param publish hand the report to [publisher], which stores it as the latest run (FR8)
     */
    fun run(
        metadata: RunMetadata,
        tolerance: Double = BaselineComparator.DEFAULT_TOLERANCE,
        updateBaseline: Boolean = false,
        publish: Boolean = false,
        publisher: (ObjectNode) -> Unit = {},
    ): EvalReport {
        val fixtures = FixtureLoader(evalDir.resolve("fixtures"))
        val runner =
            EvalRunner(
                target = target,
                fixtures = fixtures::load,
                loader = fixtures,
                scorer = Scorer(edges),
                thresholds = ThresholdEvaluator(questions.thresholds(evalDir.resolve("thresholds.yaml"))),
                clock = clock,
            )
        val baselineFile = evalDir.resolve("baseline.json")
        val baseline = questions.baseline(baselineFile)
        val report =
            runner.run(
                questions = questions.loadAll(evalDir.resolve("questions")),
                metadata = metadata,
                baseline = if (updateBaseline) null else baseline,
                comparator = BaselineComparator(tolerance),
            )

        Files.createDirectories(reportDir)
        Files.writeString(reportDir.resolve("report.json"), writer.jsonText(report))
        Files.writeString(reportDir.resolve("report.md"), writer.markdown(report, baseline))
        if (updateBaseline && report.passed) writeBaseline(baselineFile, Baseline.of(report))
        if (publish) publisher(writer.json(report))
        return report
    }

    private fun writeBaseline(
        file: Path,
        baseline: Baseline,
    ) {
        val mapper = ObjectMapper().registerKotlinModule().enable(SerializationFeature.INDENT_OUTPUT)
        Files.writeString(file, mapper.writeValueAsString(baseline) + "\n")
    }
}
