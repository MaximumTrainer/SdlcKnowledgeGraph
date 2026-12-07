package com.repodatagraph.eval

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Each persisted query's answer reduced to node ids, their confidence and relationships (#32 FR3). */
class AnswerExtractorTest {
    private val json = ObjectMapper()

    private fun extract(
        query: String,
        data: String,
    ) = AnswerExtractor.extract(query, json.readTree(data))

    @Test
    fun `findNode names the node at its provenance's confidence, or nothing`() {
        assertEquals(
            Answer(mapOf("Repository:r" to 1.0)),
            extract("findNode", """{"node":{"id":"Repository:r","provenance":{"confidence":1.0}}}"""),
        )
        assertEquals(Answer(), extract("findNode", """{"node":null}"""))
    }

    @Test
    fun `nodeNeighbourhood names each other end, and each relationship in its stored direction`() {
        val answer =
            extract(
                "nodeNeighbourhood",
                """
                {"node":{"id":"Repository:payments"},"edges":[
                  {"type":"OWNED_BY","direction":"out","other":{"id":"Team:t"},"provenance":{"confidence":1.0}},
                  {"type":"DEPENDS_ON","direction":"in","other":{"id":"Repository:web"},"provenance":{"confidence":0.9}}]}
                """,
            )

        assertEquals(mapOf("Team:t" to 1.0, "Repository:web" to 0.9), answer.nodes)
        assertEquals(
            setOf(
                EdgeTriple("OWNED_BY", "Repository:payments", "Team:t"),
                EdgeTriple("DEPENDS_ON", "Repository:web", "Repository:payments"),
            ),
            answer.edges,
        )
    }

    @Test
    fun `blastRadius names each affected node at its path's confidence, and every step`() {
        val answer =
            extract(
                "blastRadius",
                """
                {"impact":{"affected":[
                  {"node":{"id":"CloudResource:c"},"confidence":0.95,"path":[{"edge":"OWNS_RESOURCE","from":"Repository:r","to":"CloudResource:c"}]},
                  {"node":{"id":"ConfigurationItem:i"},"confidence":0.95,"path":[
                    {"edge":"OWNS_RESOURCE","from":"Repository:r","to":"CloudResource:c"},
                    {"edge":"DEPENDED_ON_BY","from":"CloudResource:c","to":"ConfigurationItem:i"}]}]}}
                """,
            )

        assertEquals(mapOf("CloudResource:c" to 0.95, "ConfigurationItem:i" to 0.95), answer.nodes)
        assertEquals(2, answer.edges.size)
    }

    @Test
    fun `whoOwns names each owning team, and the steps that say so`() {
        val answer =
            extract(
                "whoOwns",
                """
                {"owners":{"owners":[{"team":{"id":"Team:t"},"confidence":0.95,"via":[
                  {"edge":"OWNED_BY_REPO","from":"CloudResource:c","to":"Repository:r"},
                  {"edge":"OWNED_BY","from":"Repository:r","to":"Team:t"}]}]}}
                """,
            )

        assertEquals(mapOf("Team:t" to 0.95), answer.nodes)
        assertEquals(
            setOf(EdgeTriple("OWNED_BY_REPO", "CloudResource:c", "Repository:r"), EdgeTriple("OWNED_BY", "Repository:r", "Team:t")),
            answer.edges,
        )
    }

    @Test
    fun `whyDeployFailed names the lineage, the last success, each changed dependency and each reason`() {
        val answer =
            extract(
                "whyDeployFailed",
                """
                {"whyDeploymentFailed":{"artifact":{"id":"Artifact:a"},"repository":{"id":"Repository:r"},"pipeline":null,
                 "environment":{"id":"Environment:production"},"changedDependencies":[{"id":"Deployment:d2"}],
                 "precedingSuccessfulDeployment":{"id":"Deployment:d1"},
                 "reasons":[{"kind":"COMMIT_CHANGED"},{"kind":"DEPENDENCY_CHANGED"},{"kind":"DEPENDENCY_CHANGED"}]}}
                """,
            )

        assertEquals(
            setOf(
                "Artifact:a",
                "Repository:r",
                "Environment:production",
                "Deployment:d1",
                "Deployment:d2",
                "reason:COMMIT_CHANGED",
                "reason:DEPENDENCY_CHANGED",
            ),
            answer.nodes.keys,
        )
    }

    @Test
    fun `any other query names every id it holds`() {
        assertEquals(
            setOf("Deployment:a", "Incident:b"),
            extract("openIncidentsForRepo", """{"edges":[{"other":{"id":"Incident:b"}},{"x":[{"id":"Deployment:a"}]}]}""").nodes.keys,
        )
    }
}
