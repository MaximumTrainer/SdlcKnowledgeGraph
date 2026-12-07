package com.repodatagraph.eval

// The answer-quality harness's vocabulary (#32, ADR-0027): a golden question, what it expects, what
// the graph answered, how well the answer scored, and the report a run writes.
//
// A node is named by its id, `Type:key`, because a key alone is not unique across types; a
// relationship by its stored type and its two ends, in the direction it is stored.

/** A relationship as it is stored: `(type, from, to)`, each end a node id. */
data class EdgeTriple(
    val type: String,
    val from: String,
    val to: String,
) {
    override fun toString(): String = "$type($from -> $to)"
}

/** Who asks a question. An agent or a service asks the agent query API; a user asks /graphql. */
data class EvalSubject(
    val kind: String = AGENT,
    val name: String? = null,
    val roles: List<String> = emptyList(),
) {
    val isPerson: Boolean get() = kind == USER

    /** The subject's name, or the one the harness gives an agent or a user it names none for. */
    val principal: String get() = name ?: if (isPerson) DEFAULT_USER else DEFAULT_AGENT

    companion object {
        const val AGENT = "agent"
        const val SERVICE = "service"
        const val USER = "user"
        const val DEFAULT_AGENT = "eval-agent"
        const val DEFAULT_USER = "eval-viewer"
    }
}

/** What a correct answer holds, and what it must never hold. `edges` null leaves edges unscored. */
data class Expected(
    val nodes: List<String> = emptyList(),
    val edges: List<EdgeTriple>? = null,
    val forbidden: List<String> = emptyList(),
)

/** One golden question: a persisted query, its variables, the fixtures it is asked of and its expectation. */
data class Question(
    val id: String,
    val query: String,
    val variables: Map<String, Any?> = emptyMap(),
    val fixtures: List<String> = emptyList(),
    val expected: Expected = Expected(),
    val thresholds: Map<String, Double> = emptyMap(),
    val tags: List<String> = emptyList(),
    val subject: EvalSubject = EvalSubject(),
)

/** What the graph answered, reduced to what is scored: node ids with their confidence, and relationships. */
data class Answer(
    val nodes: Map<String, Double?> = emptyMap(),
    val edges: Set<EdgeTriple> = emptySet(),
)

/** The metrics a question, a query type or a run is scored on. Edge metrics are null when edges are not scored. */
data class Scores(
    val precision: Double,
    val recall: Double,
    val f1: Double,
    val weightedRecall: Double,
    val edgePrecision: Double? = null,
    val edgeRecall: Double? = null,
    val edgeF1: Double? = null,
) {
    /** The scores by name, as thresholds and baselines name them; an unscored metric is absent. */
    fun byName(): Map<String, Double> =
        listOfNotNull(
            PRECISION to precision,
            RECALL to recall,
            F1 to f1,
            WEIGHTED_RECALL to weightedRecall,
            edgePrecision?.let { EDGE_PRECISION to it },
            edgeRecall?.let { EDGE_RECALL to it },
            edgeF1?.let { EDGE_F1 to it },
        ).toMap()

    companion object {
        const val PRECISION = "precision"
        const val RECALL = "recall"
        const val F1 = "f1"
        const val WEIGHTED_RECALL = "weightedRecall"
        const val EDGE_PRECISION = "edgePrecision"
        const val EDGE_RECALL = "edgeRecall"
        const val EDGE_F1 = "edgeF1"
        const val LATENCY_P95_MS = "latencyP95Ms"

        val NAMES = listOf(PRECISION, RECALL, F1, WEIGHTED_RECALL, EDGE_PRECISION, EDGE_RECALL, EDGE_F1)
    }
}

/** Why a question, a query type or the run failed. */
data class Failure(
    val reason: String,
    val question: String? = null,
    val type: String? = null,
    val detail: String? = null,
) {
    companion object {
        const val FORBIDDEN = "forbidden node"
        const val BELOW_THRESHOLD = "below threshold"
        const val LATENCY = "latency above threshold"
        const val QUERY_FAILED = "query failed"
        const val UNKNOWN_QUERY = "unknown query"

        fun regression(tolerance: Double): String = "regression > ${format(tolerance)} vs baseline"

        /** A score as the report and the failures print it. */
        fun format(value: Double): String = "%.2f".format(java.util.Locale.ROOT, value)
    }
}

/** How one question scored. */
data class QuestionResult(
    val question: Question,
    val scores: Scores,
    val latencyMs: Long,
    val missing: List<String> = emptyList(),
    val unexpected: List<String> = emptyList(),
    val missingEdges: List<EdgeTriple> = emptyList(),
    val unexpectedEdges: List<EdgeTriple> = emptyList(),
    val forbiddenHits: List<String> = emptyList(),
    val error: String? = null,
    val failures: List<Failure> = emptyList(),
) {
    val passed: Boolean get() = failures.isEmpty()
}

/** A query type's, or the whole run's, macro-averaged scores and p95 latency. */
data class Aggregate(
    val scores: Scores,
    val latencyP95Ms: Long,
    val questions: Int,
)

/** A whole run: what was asked, of which build, and how it scored. */
data class EvalReport(
    val runAt: String,
    val gitSha: String,
    val ontologyVersion: String,
    val policyRevision: String,
    val overall: Aggregate,
    val byType: Map<String, Aggregate>,
    val questions: List<QuestionResult>,
    val failures: List<Failure>,
) {
    val passed: Boolean get() = failures.isEmpty()
}
