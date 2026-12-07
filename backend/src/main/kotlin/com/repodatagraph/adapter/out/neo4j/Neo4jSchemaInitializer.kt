package com.repodatagraph.adapter.out.neo4j

import com.repodatagraph.domain.ontology.OntologyRegistry
import com.repodatagraph.observability.LogEvents
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.data.neo4j.core.Neo4jClient
import org.springframework.stereotype.Component

/**
 * Creates one uniqueness constraint per declared node type, and one more for each type's alias.
 *
 * Identity is only worth deriving if the database enforces it. Without the constraint, a race
 * between two connectors reporting the same repository produces two nodes and every traversal
 * afterwards is subtly wrong. The constraint turns that into a write failure instead.
 *
 * Runs before the ontology version is recorded, so the Ontology node itself is written under the
 * same guarantee.
 */
@Component
@Order(SCHEMA_INITIALIZER_ORDER)
class Neo4jSchemaInitializer(
    private val neo4jClient: Neo4jClient,
    private val registry: OntologyRegistry,
    private val cypher: CypherBuilder,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun createConstraints() {
        registry.allNodeTypes().forEach { nodeType ->
            val label = cypher.nodeLabel(nodeType.name)
            val lowered = label.lowercase()

            // IF NOT EXISTS makes this safe to run on every start.
            neo4jClient
                .query("CREATE CONSTRAINT ${lowered}_key IF NOT EXISTS FOR (n:$label) REQUIRE n.key IS UNIQUE")
                .run()

            // Provenance is queried when tracing where facts came from, and when reversing a bad sync.
            neo4jClient
                .query("CREATE INDEX ${lowered}_prov_source IF NOT EXISTS FOR (n:$label) ON (n.prov_sourceSystem)")
                .run()

            // An alias is unique where every part of it is present (#88): a node that lacks any part
            // is outside the constraint, which is what lets a repository exist before its provider
            // id is known. One constraint over all the parts, so a GitHub id and a GitLab id that
            // happen to be the same number do not collide.
            if (nodeType.alias.isNotEmpty()) {
                val properties = nodeType.alias.joinToString { "n.${cypher.propertyName(nodeType.name, it)}" }
                neo4jClient
                    .query("CREATE CONSTRAINT ${lowered}_alias IF NOT EXISTS FOR (n:$label) REQUIRE ($properties) IS UNIQUE")
                    .run()
            }
        }

        // The change log (#76): one counter, and its events read by sequence and found by when.
        neo4jClient
            .query(
                "CREATE CONSTRAINT changefeed_key IF NOT EXISTS FOR (n:${ChangeLogCypher.FEED_LABEL}) REQUIRE n.key IS UNIQUE",
            ).run()
        neo4jClient
            .query("CREATE INDEX changeevent_sequence IF NOT EXISTS FOR (n:${ChangeLogCypher.LABEL}) ON (n.sequence)")
            .run()
        neo4jClient
            .query("CREATE INDEX changeevent_occurred IF NOT EXISTS FOR (n:${ChangeLogCypher.LABEL}) ON (n.occurredAt)")
            .run()
        // A derived event (#89) is logged once: its id is looked up before every append.
        neo4jClient
            .query(
                "CREATE INDEX changeevent_event_id IF NOT EXISTS FOR (n:${ChangeLogCypher.LABEL}) ON (n.${Neo4jDerivedEventLog.EVENT_ID})",
            ).run()

        // An outcome finds the decision it names by its correlation id (#78).
        neo4jClient
            .query("CREATE INDEX decision_ref IF NOT EXISTS FOR (n:Decision) ON (n.decisionRef)")
            .run()

        // The latest evaluation run is the one that ran last (#32).
        neo4jClient
            .query("CREATE INDEX evalrun_run_at IF NOT EXISTS FOR (n:EvalRun) ON (n.runAt)")
            .run()

        LogEvents.ontologyConstraintsEnsured(registry.allNodeTypes().size)
    }
}

const val SCHEMA_INITIALIZER_ORDER = 10
