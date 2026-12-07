import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The MCP tool manifest (#97 FR-1, FR-2): the tools an agent sees, generated from the registry so a
 * new type, property, enum value, edge or template reaches every agent without anyone writing a tool.
 */
class McpToolManifestTest {
    private val ontology =
        GenOntology(
            version = "1.2.3",
            nodeTypes =
                listOf(
                    GenNodeType(
                        name = "Service",
                        description = "A running logical component.",
                        identity = listOf("name"),
                        properties =
                            listOf(
                                GenProperty("name", "string", required = true, description = "The service's name"),
                                GenProperty(
                                    "tier",
                                    "string",
                                    required = false,
                                    description = "Criticality tier",
                                    enum = listOf("gold", "silver"),
                                    examples = listOf("gold"),
                                ),
                                GenProperty("replicas", "int", required = false, description = "How many run"),
                                GenProperty("load", "float", required = false, description = "Share of traffic"),
                                GenProperty("public", "boolean", required = false, description = "Reachable from outside"),
                                GenProperty("since", "instant", required = false, description = "When it started"),
                                GenProperty("tags", "string[]", required = true, description = "Labels it carries"),
                                GenProperty(
                                    "legacyId",
                                    "string",
                                    required = false,
                                    description = "An id from before",
                                    deprecated = GenDeprecation("1.1.0", "name"),
                                ),
                            ),
                    ),
                    GenNodeType(
                        name = "SyncRun",
                        description = "A connector run.",
                        identity = listOf("id"),
                        properties = listOf(GenProperty("id", "string", required = true, description = "The run's id")),
                        meta = true,
                    ),
                ),
            edgeTypes =
                listOf(
                    GenEdgeType("DEPENDS_ON", "A depends on B.", listOf("Service"), listOf("Service"), "DEPENDED_ON_BY", emptyList()),
                ),
            sources = listOf(GenSource("manual", "Stated by hand"), GenSource("github", null)),
            templates =
                listOf(
                    GenTemplate("change-impact", "What a change reaches", listOf("Service"), true, listOf(GenTemplateStep("DEPENDED_ON_BY"))),
                ),
        )

    private val mapper = ObjectMapper()
    private val manifest: JsonNode = mapper.readTree(McpToolManifest.json(ontology))

    private fun tool(name: String): JsonNode = manifest.path("tools").first { it.path("name").asText() == name }

    private fun names(): List<String> = manifest.path("tools").map { it.path("name").asText() }

    @Test
    fun `the manifest names the registry version it was generated from`() {
        assertEquals("1.2.3", manifest.path("ontologyVersion").asText())
    }

    @Test
    fun `the read tools come first, then one upsert per type a person may write`() {
        assertEquals(
            listOf(
                "describe_ontology",
                "find_node",
                "resolve_node",
                "get_node",
                "list_edges",
                "traverse",
                "blast_radius",
                "who_owns",
                "why_deploy_failed",
                "context_pack",
                "evaluate_policy",
                "watch_changes",
                "propose_fact",
                "start_run",
                "record_decision",
                "finish_run",
                "upsert_Service",
            ),
            names(),
        )
        assertFalse("upsert_SyncRun" in names(), "a meta type is the application's own record")
    }

    @Test
    fun `an upsert tool's schema is the registry's properties, types, enums and required flags`() {
        val upsert = tool("upsert_Service")
        assertEquals("Service", upsert.path("nodeType").asText())
        assertTrue(upsert.path("description").asText().startsWith("A running logical component."))
        val props = upsert.path("inputSchema").path("properties").path("props")
        assertEquals(listOf("name", "tags"), props.path("required").map { it.asText() })
        assertEquals(false, props.path("additionalProperties").asBoolean(true))
        val properties = props.path("properties")
        assertEquals("string", properties.path("name").path("type").asText())
        assertEquals("The service's name", properties.path("name").path("description").asText())
        assertEquals(listOf("gold", "silver"), properties.path("tier").path("enum").map { it.asText() })
        assertEquals(listOf("gold"), properties.path("tier").path("examples").map { it.asText() })
        assertEquals("integer", properties.path("replicas").path("type").asText())
        assertEquals("number", properties.path("load").path("type").asText())
        assertEquals("boolean", properties.path("public").path("type").asText())
        assertEquals("date-time", properties.path("since").path("format").asText())
        assertEquals("array", properties.path("tags").path("type").asText())
        assertEquals("string", properties.path("tags").path("items").path("type").asText())
        assertEquals(true, properties.path("legacyId").path("deprecated").asBoolean())
        assertEquals(listOf("props"), upsert.path("inputSchema").path("required").map { it.asText() })
        assertEquals(
            listOf("manual", "github"),
            upsert.path("inputSchema").path("properties").path("sourceSystem").path("enum").map { it.asText() },
        )
        assertEquals(false, upsert.path("annotations").path("readOnlyHint").asBoolean(true))
        assertEquals(false, upsert.path("annotations").path("destructiveHint").asBoolean(true))
    }

    @Test
    fun `the read tools take the registry's types, edges and templates as their enums`() {
        assertEquals(listOf("Service", "SyncRun"), tool("get_node").path("inputSchema").path("properties").path("type").path("enum").map { it.asText() })
        assertEquals(
            listOf("DEPENDS_ON"),
            tool("traverse").path("inputSchema").path("properties").path("edgeTypes").path("items").path("enum").map { it.asText() },
        )
        assertEquals(listOf("DEPENDS_ON"), tool("list_edges").path("inputSchema").path("properties").path("edgeType").path("enum").map { it.asText() })
        assertEquals(listOf("change-impact"), tool("context_pack").path("inputSchema").path("properties").path("template").path("enum").map { it.asText() })
        assertEquals(listOf("nodeId"), tool("blast_radius").path("inputSchema").path("required").map { it.asText() })
        // Every read tool; propose_fact writes a proposal, the run tools the ledger, and the upserts the graph.
        manifest.path("tools").filterNot { it.path("name").asText().let { name -> name.startsWith("upsert_") || name in LEDGER } || it.has("requiresRole") }.forEach {
            assertEquals(true, it.path("annotations").path("readOnlyHint").asBoolean(), it.path("name").asText())
        }
    }

    @Test
    fun `context_pack takes anchors or a template, a budget object and a format, none of them required alone (#79)`() {
        val schema = tool("context_pack").path("inputSchema")
        val properties = schema.path("properties")
        assertTrue(schema.path("required").isMissingNode)
        assertEquals(10, properties.path("anchors").path("maxItems").asInt())
        assertEquals(listOf("DEPENDS_ON"), properties.path("edgeTypes").path("items").path("enum").map { it.asText() })
        assertEquals(listOf("Service", "SyncRun"), properties.path("nodeTypes").path("items").path("enum").map { it.asText() })
        assertEquals(listOf("maxTokens", "maxBytes", "maxNodes"), properties.path("budget").path("properties").fieldNames().asSequence().toList())
        assertEquals(listOf("markdown", "jsonld", "json"), properties.path("format").path("enum").map { it.asText() })
        assertEquals(listOf("identity", "summary", "all"), properties.path("include").path("properties").path("properties").path("enum").map { it.asText() })
    }

    @Test
    fun `watch_changes takes an optional cursor, types the registry declares, a key prefix and a limit (#76)`() {
        val schema = tool("watch_changes").path("inputSchema")
        val properties = schema.path("properties")
        assertTrue(schema.path("required").isMissingNode, "every argument is optional: no cursor is the latest page")
        assertEquals("integer", properties.path("cursor").path("type").asText())
        assertEquals(0, properties.path("cursor").path("minimum").asInt())
        assertEquals(listOf("Service", "SyncRun"), properties.path("types").path("items").path("enum").map { it.asText() })
        assertEquals(1000, properties.path("limit").path("maximum").asInt())
        assertEquals(true, tool("watch_changes").path("annotations").path("readOnlyHint").asBoolean())
    }

    @Test
    fun `watch_changes also narrows by event kind and environment tier, from the feed's own vocabulary (#89)`() {
        val properties = tool("watch_changes").path("inputSchema").path("properties")
        assertEquals(
            listOf("cursor", "types", "ops", "environmentTiers", "keyPrefix", "limit"),
            properties.fieldNames().asSequence().toList(),
        )
        val ops = properties.path("ops").path("items").path("enum").map { it.asText() }
        assertTrue("work_item.live" in ops, ops.toString())
        assertTrue("work_item.*" in ops, ops.toString())
        assertTrue("deployment.lineage_unknown" in ops, ops.toString())
        assertEquals(
            listOf("production", "pre_production", "development", "other"),
            properties.path("environmentTiers").path("items").path("enum").map { it.asText() },
        )
    }

    @Test
    fun `propose_fact takes an ontology fact, how sure, why and on what evidence, for agent-curator only (#74)`() {
        val propose = tool("propose_fact")
        val schema = propose.path("inputSchema")
        val properties = schema.path("properties")
        assertEquals(listOf("kind", "payload", "confidence"), schema.path("required").map { it.asText() })
        assertEquals(listOf("node", "edge"), properties.path("kind").path("enum").map { it.asText() })
        assertEquals(
            listOf("Service", "DEPENDS_ON"),
            properties.path("payload").path("properties").path("type").path("enum").map { it.asText() },
            "the types a person may write and every edge type; never a meta type",
        )
        assertEquals(0.99, properties.path("confidence").path("maximum").asDouble())
        assertEquals("array", properties.path("evidence").path("type").asText())
        assertEquals("boolean", properties.path("force").path("type").asText())
        assertEquals("agent-curator", propose.path("requiresRole").asText())
        assertEquals(false, propose.path("annotations").path("readOnlyHint").asBoolean(true))
        assertEquals(false, propose.path("annotations").path("destructiveHint").asBoolean(true))
    }

    @Test
    fun `the run tools record what an agent did, for any agent, never as reads (#78)`() {
        val start = tool("start_run").path("inputSchema")
        assertEquals(listOf("goal"), start.path("required").map { it.asText() })
        assertEquals(1000, start.path("properties").path("goal").path("maxLength").asInt())

        val record = tool("record_decision").path("inputSchema")
        val properties = record.path("properties")
        assertEquals(listOf("kind", "action", "target", "rationale"), record.path("required").map { it.asText() })
        assertEquals(listOf("act", "abstain", "propose", "escalate"), properties.path("kind").path("enum").map { it.asText() })
        assertEquals(200, properties.path("action").path("maxLength").asInt())
        assertEquals(2000, properties.path("rationale").path("maxLength").asInt())
        assertEquals("string", properties.path("runId").path("type").asText())
        assertEquals(listOf("auto"), properties.path("cites").path("oneOf")[0].path("enum").map { it.asText() })
        assertEquals("array", properties.path("cites").path("oneOf")[1].path("type").asText())
        assertEquals(
            listOf("blastRadiusNodes", "maxConfidence", "minConfidence", "truncated"),
            properties.path("riskAssessment").path("properties").fieldNames().asSequence().toList(),
        )

        val finish = tool("finish_run").path("inputSchema")
        assertEquals(listOf("succeeded", "failed", "abandoned"), finish.path("properties").path("status").path("enum").map { it.asText() })
        LEDGER.forEach {
            assertTrue(tool(it).path("requiresRole").isMissingNode, "$it is listed for any agent key")
            assertEquals(false, tool(it).path("annotations").path("readOnlyHint").asBoolean(true), it)
            assertEquals(false, tool(it).path("annotations").path("destructiveHint").asBoolean(true), it)
        }
    }

    @Test
    fun `every tool says what it is for`() {
        manifest.path("tools").forEach {
            assertTrue(it.path("description").asText().length >= 20, it.path("name").asText())
            assertTrue(it.path("title").asText().isNotBlank(), it.path("name").asText())
            assertEquals("object", it.path("inputSchema").path("type").asText())
        }
    }

    @Test
    fun `generating twice gives the same bytes`() {
        assertEquals(McpToolManifest.json(ontology), McpToolManifest.json(ontology))
        assertTrue(McpToolManifest.json(ontology).endsWith("}\n"))
    }

    private companion object {
        val LEDGER = listOf("start_run", "record_decision", "finish_run")
    }
}
