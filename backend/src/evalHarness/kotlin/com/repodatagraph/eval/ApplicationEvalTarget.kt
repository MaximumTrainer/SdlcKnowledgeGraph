package com.repodatagraph.eval

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.port.out.GraphStore
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The running application as the harness evaluates it (#32 FR2).
 *
 * Fixtures are written through the [GraphStore], never a connector, after [reset] has emptied the
 * graph. A question is asked over HTTP the way its subject would ask it: an agent or a service posts
 * the persisted query, named by its hash, to `POST /graphql/agent` with its own key; a person, whom
 * the agent query API refuses (`agents.api`), posts the same document to `/graphql`. Both are decided
 * and filtered by the policy exactly as they are for anyone else.
 *
 * @param authorization the Authorization header a subject sends
 * @param administrator the Authorization header of a user who may register service principals
 * @param ownedBy the team every agent the harness registers is owned by; a fixture must declare it
 */
class ApplicationEvalTarget(
    private val baseUrl: String,
    private val graphStore: GraphStore,
    private val reset: () -> Unit,
    private val authorization: (EvalSubject) -> String,
    private val administrator: String,
    private val ownedBy: String = DEFAULT_OWNER,
    private val objectMapper: ObjectMapper = ObjectMapper(),
) : EvalTarget {
    private val http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
    private val persisted: Map<String, Persisted> by lazy { manifest() }

    override fun seed(graph: SeedGraph) {
        reset()
        graph.nodes.forEach(graphStore::upsertNode)
        graph.edges.forEach(graphStore::upsertEdge)
    }

    override fun register(subjects: Set<EvalSubject>) {
        subjects.map { it.principal to it.kind }.distinct().forEach { (name, kind) ->
            val body =
                mapOf(
                    "name" to name,
                    "ownedBy" to ownedBy,
                    "description" to "The answer-quality harness's $kind",
                    "kind" to kind,
                )
            val response = post("/api/v1/service-principals", body, administrator)
            check(response.statusCode() == CREATED || response.statusCode() == CONFLICT) {
                "registering $name failed with ${response.statusCode()}: ${response.body()}"
            }
        }
    }

    override fun ask(question: Question): QueryResponse {
        val query = persisted[question.query] ?: return QueryResponse(error = "${Failure.UNKNOWN_QUERY} ${question.query}")
        val response =
            if (question.subject.isPerson) {
                post(GRAPHQL, mapOf("query" to query.document, "variables" to question.variables), authorization(question.subject))
            } else {
                post(AGENT_GRAPHQL, mapOf("id" to query.id, "variables" to question.variables), authorization(question.subject))
            }
        val body = runCatching { objectMapper.readTree(response.body()) }.getOrNull()
        val errors = body?.path("errors")
        return when {
            response.statusCode() != OK -> QueryResponse(error = "HTTP ${response.statusCode()}: ${response.body().take(ERROR_CHARS)}")
            errors != null && errors.isArray && !errors.isEmpty -> QueryResponse(error = errors.toString().take(ERROR_CHARS))
            else -> QueryResponse(data = body?.path("data"))
        }
    }

    /** A GET as [caller], for the suite's own reads: the ontology version, the policy revision, the report. */
    fun get(
        path: String,
        caller: String = administrator,
    ): Pair<Int, JsonNode?> {
        val request =
            HttpRequest
                .newBuilder(URI.create(baseUrl + path))
                .header(AUTHORIZATION, caller)
                .timeout(TIMEOUT)
                .GET()
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        return response.statusCode() to runCatching { objectMapper.readTree(response.body()) }.getOrNull()
    }

    private fun post(
        path: String,
        body: Any,
        authorization: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI.create(baseUrl + path))
                .header(AUTHORIZATION, authorization)
                .header("Content-Type", "application/json")
                .timeout(TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun manifest(): Map<String, Persisted> {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream(MANIFEST)) { "no $MANIFEST on the classpath" }
        val queries = stream.use { objectMapper.readTree(it) }.path("queries")
        return queries.associate { it.path("name").asText() to Persisted(it.path("id").asText(), it.path("document").asText()) }
    }

    private data class Persisted(
        val id: String,
        val document: String,
    )

    companion object {
        const val DEFAULT_OWNER = "platform-team"
        private const val MANIFEST = "graphql/persisted-queries.json"
        private const val GRAPHQL = "/graphql"
        private const val AGENT_GRAPHQL = "/graphql/agent"
        private const val AUTHORIZATION = "Authorization"
        private const val OK = 200
        private const val CREATED = 201
        private const val CONFLICT = 409
        private const val ERROR_CHARS = 500
        private val TIMEOUT = Duration.ofSeconds(30)
    }
}
