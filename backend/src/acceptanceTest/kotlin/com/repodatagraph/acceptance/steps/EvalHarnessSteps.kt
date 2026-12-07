package com.repodatagraph.acceptance.steps

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.convertValue
import com.repodatagraph.acceptance.support.ApiWorld
import com.repodatagraph.acceptance.support.dig
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.`in`.EvalRunUseCase
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.eval.ApplicationEvalTarget
import com.repodatagraph.eval.Baseline
import com.repodatagraph.eval.BaselineComparator
import com.repodatagraph.eval.EdgeMatcher
import com.repodatagraph.eval.EvalCredentials
import com.repodatagraph.eval.EvalReport
import com.repodatagraph.eval.EvalRunner
import com.repodatagraph.eval.EvalSuite
import com.repodatagraph.eval.Fixture
import com.repodatagraph.eval.FixtureEdge
import com.repodatagraph.eval.FixtureLoader
import com.repodatagraph.eval.FixtureProvenance
import com.repodatagraph.eval.Question
import com.repodatagraph.eval.QuestionLoader
import com.repodatagraph.eval.QuestionResult
import com.repodatagraph.eval.ReportWriter
import com.repodatagraph.eval.RunMetadata
import com.repodatagraph.eval.Scorer
import com.repodatagraph.eval.Scores
import com.repodatagraph.eval.ThresholdEvaluator
import com.repodatagraph.support.TestPrincipalConfig
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.core.env.Environment
import org.springframework.data.neo4j.core.Neo4jClient
import java.nio.file.Files
import java.nio.file.Path

/**
 * The answer-quality harness (#32), run in-process against the tiny golden set under
 * src/acceptanceTest/resources/eval: fixtures written through the graph store, questions asked over
 * HTTP as a registered agent or a viewer, scored, held to thresholds and a baseline, and published.
 */
class EvalHarnessSteps(
    private val world: ApiWorld,
    private val graphStore: GraphStore,
    private val neo4jClient: Neo4jClient,
    private val registry: OntologyRegistry,
    private val evalRuns: EvalRunUseCase,
    private val objectMapper: ObjectMapper,
    private val environment: Environment,
) {
    private val evalDir: Path = Path.of(checkNotNull(javaClass.classLoader.getResource("eval")).toURI())
    private val loader = FixtureLoader(evalDir.resolve("fixtures"))
    private val fixtures = linkedMapOf<String, Fixture>()
    private var question: Question? = null
    private var baseline: Baseline? = null
    private var expectedRecall: Double? = null
    private var publish = false
    private var report: EvalReport? = null

    @Given("fixtures {string} and {string} are loaded")
    fun fixturesAreLoaded(
        first: String,
        second: String,
    ) {
        listOf(first, second).forEach { fixtures[it] = loader.load(it) }
    }

    @Given("question {string} expects the Lambda, the ServiceNow CI and repo {string}")
    fun questionExpects(
        id: String,
        repo: String,
    ) {
        val loaded = question(id)
        assertEquals(setOf(LAMBDA, SERVICENOW_CI, "$REPOSITORY$ORG$repo"), loaded.expected.nodes.toSet())
        question = loaded
    }

    @Given("the OWNS_RESOURCE edge to the Lambda is absent from the fixtures")
    fun theEdgeIsAbsent() {
        fixtures.replaceAll { _, fixture -> fixture.without { it.type == "OWNS_RESOURCE" && it.to == LAMBDA } }
    }

    @Given("the fixtures link {string} to the Lambda with confidence {double} and inferred true")
    fun theFixturesLink(
        repo: String,
        confidence: Double,
    ) {
        val edge =
            FixtureEdge(
                type = "DEPENDS_ON",
                from = "$REPOSITORY$repo",
                to = LAMBDA,
                props = mapOf("kind" to "api"),
                provenance = FixtureProvenance(source = "link-engine", confidence = confidence, inferred = true),
            )
        fixtures[AWS] = fixtures.getValue(AWS).plus(edge)
    }

    @Given("the question sets minConfidence {double} and forbids {string}")
    fun theQuestionForbids(
        minConfidence: Double,
        repo: String,
    ) {
        val loaded = question(PAYMENTS_QUESTION)
        question =
            loaded.copy(
                variables = loaded.variables + ("minConfidence" to minConfidence),
                expected = loaded.expected.copy(forbidden = listOf("$REPOSITORY$repo")),
            )
    }

    @When("the question lowers minConfidence to {double}")
    fun theQuestionLowersMinConfidence(minConfidence: Double) {
        val current = checkNotNull(question)
        question = current.copy(variables = current.variables + ("minConfidence" to minConfidence))
    }

    @Given("question {string} runs as subject kind {string} role {string} and does not expect ServicePrincipal nodes")
    fun questionRunsAs(
        id: String,
        kind: String,
        role: String,
    ) {
        val loaded = question(id)
        assertEquals(kind, loaded.subject.kind)
        assertEquals(listOf(role), loaded.subject.roles)
        assertTrue(loaded.expected.nodes.none { it.startsWith(SERVICE_PRINCIPAL) }, loaded.expected.nodes.toString())
        question = loaded
    }

    @When("the eval runner executes the question")
    fun theRunnerExecutesTheQuestion() {
        report = runner().run(listOf(checkNotNull(question)), metadata())
    }

    @When("the eval runner executes {string}")
    fun theRunnerExecutes(id: String) {
        question = question(id)
        theRunnerExecutesTheQuestion()
    }

    @Then("node precision is {double} and node recall is {double} and the question passes")
    fun nodePrecisionAndRecall(
        precision: Double,
        recall: Double,
    ) {
        val result = result()
        assertEquals(precision, result.scores.precision, TOLERANCE, result.toString())
        assertEquals(recall, result.scores.recall, TOLERANCE, result.toString())
        assertTrue(result.passed, result.failures.toString())
        assertTrue(report().passed, report().failures.toString())
    }

    @Then("node recall is below {double} and the run fails with the question listed under {string}")
    fun recallIsBelow(
        floor: Double,
        field: String,
    ) {
        val result = result()
        assertTrue(result.scores.recall < floor, "recall ${result.scores.recall}")
        assertTrue(LAMBDA in result.missing, result.missing.toString())
        assertFalse(report().passed)
        val listed = ReportWriter().json(report()).path(field).map { it.path("question").asText() }
        assertTrue(result.question.id in listed, "$listed")
    }

    @Then("{string} is not returned and the question passes")
    fun isNotReturned(repo: String) {
        val result = result()
        assertTrue(result.forbiddenHits.isEmpty(), result.forbiddenHits.toString())
        assertFalse("$REPOSITORY$repo" in result.unexpected, result.unexpected.toString())
        assertTrue(result.passed, result.failures.toString())
    }

    @Then("{string} is returned and the run fails with reason {string}")
    fun isReturnedAndFails(
        repo: String,
        reason: String,
    ) {
        val result = result()
        assertEquals(listOf("$REPOSITORY$repo"), result.forbiddenHits)
        assertFalse(report().passed)
        assertTrue(report().failures.any { it.question == result.question.id && it.reason == reason }, report().failures.toString())
    }

    @Then("precision is {double} and the ServicePrincipal node is counted neither as missing nor unexpected")
    fun precisionWithPolicy(precision: Double) {
        val result = result()
        assertEquals(precision, result.scores.precision, TOLERANCE, result.toString())
        assertTrue((result.missing + result.unexpected).none { it.startsWith(SERVICE_PRINCIPAL) }, result.toString())
        assertTrue(result.passed, result.failures.toString())
    }

    @Given("eval\\/baseline.json records blastRadius recall {double}")
    fun theBaselineRecords(recall: Double) {
        baseline = Baseline(byType = mapOf(BLAST_RADIUS to mapOf(Scores.RECALL to recall)))
    }

    @Given("the current run scores blastRadius recall {double} \\(above the absolute threshold {double})")
    fun theCurrentRunScores(
        recall: Double,
        floor: Double,
    ) {
        assertTrue(recall > floor)
        expectedRecall = recall
        question = question(HUB_QUESTION)
    }

    @When("the eval suite completes")
    fun theSuiteCompletes() {
        report = runner().run(listOf(checkNotNull(question)), metadata(), checkNotNull(baseline), BaselineComparator())
    }

    @Then("the suite fails with reason {string}")
    fun theSuiteFailsWith(reason: String) {
        val report = report()
        assertEquals(
            checkNotNull(expectedRecall),
            report.byType
                .getValue(BLAST_RADIUS)
                .scores.recall,
            TOLERANCE,
        )
        assertTrue(report.questions.all { it.passed }, "a threshold failed rather than the baseline: ${report.failures}")
        assertFalse(report.passed)
        assertTrue(report.failures.any { it.reason == reason && it.type == BLAST_RADIUS }, report.failures.toString())
    }

    @Given("eval.publish is true")
    fun evalPublishIsTrue() {
        publish = true
    }

    @When("the eval suite completes successfully")
    fun theSuiteCompletesSuccessfully() {
        val reports = Path.of("build/reports/eval-acceptance")
        val suite = EvalSuite(evalDir, reports, target(), edges())
        report = suite.run(metadata(), publish = publish, publisher = { evalRuns.record(objectMapper.convertValue(it)) })
        assertTrue(report().passed, report().failures.toString())
        assertTrue(Files.isRegularFile(reports.resolve("report.json")) && Files.isRegularFile(reports.resolve("report.md")))
    }

    @Then("GET \\/api\\/v1\\/eval\\/latest returns overall.f1 and byType.blastRadius.recall")
    fun getLatestReturns() {
        world.get("/api/v1/eval/latest")
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        val body = world.lastBody()
        // The report keeps four places.
        assertEquals(report().overall.scores.f1, body.dig("overall.f1").asDouble(), ROUNDED)
        assertEquals(
            report()
                .byType
                .getValue(BLAST_RADIUS)
                .scores.recall,
            body.dig("byType.blastRadius.recall").asDouble(),
            ROUNDED,
        )
    }

    @Then("GET \\/api\\/v1\\/eval\\/runs lists the run")
    fun getRunsListsTheRun() {
        val id = world.lastBody().path("id").asText()
        world.get("/api/v1/eval/runs?limit=5")
        assertEquals(200, world.lastStatus(), world.lastResponse().body)
        assertEquals(
            id,
            world
                .lastBody()
                .path("items")
                .first()
                .path("id")
                .asText(),
        )
    }

    private fun question(id: String): Question = QuestionLoader().parse(Files.readString(evalDir.resolve("questions/$id.yaml")))

    private fun runner(): EvalRunner =
        EvalRunner(
            target = target(),
            fixtures = { fixtures[it] ?: loader.load(it) },
            loader = loader,
            scorer = Scorer(edges()),
            thresholds = ThresholdEvaluator(QuestionLoader().thresholds(evalDir.resolve("thresholds.yaml"))),
        )

    private fun target(): ApplicationEvalTarget =
        ApplicationEvalTarget(
            baseUrl = "http://127.0.0.1:${environment.getProperty("local.server.port")}",
            graphStore = graphStore,
            reset = { neo4jClient.query("MATCH (n) WHERE NOT n:Ontology DETACH DELETE n").run() },
            authorization = { TestPrincipalConfig.authorizationWith(EvalCredentials.claims(it)) },
            administrator = TestPrincipalConfig.AUTHORIZATION,
        )

    private fun edges() = EdgeMatcher(registry.allEdgeTypes().associate { it.inverse to it.name })

    private fun metadata() =
        RunMetadata(gitSha = "0123456789abcdef0123456789abcdef01234567", ontologyVersion = registry.version, policyRevision = "test")

    private fun report(): EvalReport = checkNotNull(report) { "the harness has not run" }

    private fun result(): QuestionResult = report().questions.single()

    private companion object {
        const val REPOSITORY = "Repository:"
        const val SERVICE_PRINCIPAL = "ServicePrincipal:"
        const val LAMBDA = "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"
        const val SERVICENOW_CI = "ConfigurationItem:servicenow:sn:a1"
        const val AWS = "aws-prod"
        const val BLAST_RADIUS = "blastRadius"
        const val PAYMENTS_QUESTION = "q-blast-radius-payments-lambda"
        const val HUB_QUESTION = "q-blast-radius-hub"
        const val TOLERANCE = 1e-9
        const val ROUNDED = 1e-4
        const val ORG = "github.com/acme/"
    }
}
