package com.repodatagraph.eval

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.convertValue
import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.domain.port.`in`.EvalRunUseCase
import com.repodatagraph.domain.port.out.GraphStore
import com.repodatagraph.support.Neo4jTestcontainersConfig
import com.repodatagraph.support.TestPrincipalConfig
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.data.neo4j.core.Neo4jClient
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * The golden question set (#32, ADR-0027), run against the real application on Testcontainers Neo4j.
 *
 * Every question in eval/questions is asked through the agent query API by a registered agent, or
 * through /graphql by a user where the question says so, after its fixtures have been written through
 * the graph store. The run fails when a question or a query type is below eval/thresholds.yaml, a
 * forbidden node comes back, or a score fell more than the tolerance below eval/baseline.json. The
 * report is written to build/reports/eval, and published as the latest EvalRun with -Deval.publish=true.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "sdlc.auth.issuer-uri=${TestPrincipalConfig.ISSUER}",
        "sdlc.auth.jwk-set-uri=${TestPrincipalConfig.JWK_SET_URI}",
        // The harness asks every question twice in a few seconds; the agent's bucket must not refuse it.
        "sdlc.agents.rate-limit.requests-per-minute=60000",
        "sdlc.agents.rate-limit.burst=10000",
        // Nothing scheduled may change the graph under a question: no link resolution, no archive.
        "links.schedule=-",
        "lifecycle.archive.enabled=false",
    ],
)
@Import(Neo4jTestcontainersConfig::class, TestPrincipalConfig::class)
class EvalSuiteTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var graphStore: GraphStore

    @Autowired
    private lateinit var neo4jClient: Neo4jClient

    @Autowired
    private lateinit var registry: OntologyRegistry

    @Autowired
    private lateinit var evalRuns: EvalRunUseCase

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Test
    fun `the golden questions meet their thresholds and do not regress`() {
        val target =
            ApplicationEvalTarget(
                baseUrl = "http://127.0.0.1:$port",
                graphStore = graphStore,
                reset = { neo4jClient.query("MATCH (n) WHERE NOT n:Ontology DETACH DELETE n").run() },
                authorization = { TestPrincipalConfig.authorizationWith(EvalCredentials.claims(it)) },
                administrator = TestPrincipalConfig.AUTHORIZATION,
            )
        val suite =
            EvalSuite(
                evalDir = Path.of(System.getProperty("eval.dir", "../eval")),
                reportDir = Path.of(System.getProperty("eval.reports", "build/reports/eval")),
                target = target,
                edges = EdgeMatcher(registry.allEdgeTypes().associate { it.inverse to it.name }),
            )
        val policy = target.get("/api/v1/policy").second
        val report =
            suite.run(
                metadata =
                    RunMetadata(
                        gitSha = System.getProperty("eval.gitSha") ?: headCommit(),
                        ontologyVersion = registry.version,
                        policyRevision = policy?.path("revision")?.asText().orEmpty(),
                    ),
                tolerance = System.getProperty("eval.regression-tolerance")?.toDouble() ?: BaselineComparator.DEFAULT_TOLERANCE,
                updateBaseline = System.getProperty("eval.updateBaseline").toBoolean(),
                publish = System.getProperty("eval.publish").toBoolean(),
                publisher = { evalRuns.record(objectMapper.convertValue(it)) },
            )

        assertTrue(report.passed) {
            "the golden set failed:\n" +
                report.failures.joinToString("\n") { listOfNotNull(it.question, it.type, it.reason, it.detail).joinToString(": ") }
        }
    }

    /** The commit checked out, for a local run; CI names it with GITHUB_SHA. */
    private fun headCommit(): String =
        runCatching {
            val process = ProcessBuilder("git", "rev-parse", "HEAD").redirectErrorStream(true).start()
            process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            process.inputStream
                .bufferedReader()
                .readText()
                .trim()
                .takeIf { it.length == SHA_LENGTH }
        }.getOrNull() ?: "unknown"

    private companion object {
        const val GIT_TIMEOUT_SECONDS = 10L
        const val SHA_LENGTH = 40
    }
}
