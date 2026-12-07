package com.repodatagraph.adapter.`in`.graphql.agent

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import graphql.parser.Parser
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.UnExecutableSchemaGenerator
import graphql.validation.Validator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import java.security.MessageDigest
import java.util.Locale

/**
 * The persisted queries an agent may run (#31 FR1, FR2): the committed manifest, each query addressed
 * by the SHA-256 of its text, each one a query the schema can answer, and nothing that writes.
 */
class PersistedQueriesTest {
    private val queries = PersistedQueries.load(DefaultResourceLoader().getResource(PersistedQueries.LOCATION), jacksonObjectMapper())

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the manifest holds the queries the issue names`() {
        assertEquals(
            listOf(
                "blastRadius",
                "findNode",
                "nodeNeighbourhood",
                "openIncidentsForRepo",
                "recentDeployments",
                "whoOwns",
                "whyDeployFailed",
            ),
            queries.all().map { it.name },
        )
        queries.all().forEach { assertEquals(sha256(it.document), it.id, it.name) }
    }

    @Test
    fun `every persisted query is valid against the schema the API serves`() {
        val types = TypeDefinitionRegistry()
        PathMatchingResourcePatternResolver().getResources("classpath:graphql/*.graphqls").forEach {
            types.merge(SchemaParser().parse(it.inputStream.reader()))
        }
        val schema = UnExecutableSchemaGenerator.makeUnExecutableSchema(types)

        queries.all().forEach { query ->
            val errors = Validator().validateDocument(schema, Parser.parse(query.document), Locale.ROOT)
            assertEquals(emptyList<Any>(), errors.map { it.message }, query.name)
        }
    }

    @Test
    fun `a query is found by its hash, by its name, and by neither when it is not there`() {
        val whoOwns = queries.byName("whoOwns")!!

        assertEquals(whoOwns, queries.find(whoOwns.id))
        assertEquals(whoOwns, queries.find("whoOwns"))
        assertNull(queries.find("0".repeat(64)))
    }

    @Test
    fun `a query declares its variables, so an agent knows what to send`() {
        val whoOwns = queries.byName("whoOwns")!!

        assertEquals(listOf(PersistedQuery.Variable("nodeId", "ID!", required = true, defaultValue = null)), whoOwns.variables)
    }

    @Test
    fun `a query knows its depth and its complexity`() {
        val query = PersistedQuery.of("probe", "query probe {\n  a {\n    b\n    c {\n      d\n    }\n  }\n}\n", "")

        assertEquals(3, query.depth)
        assertEquals(4, query.complexity)
    }

    @Test
    fun `a mutation, or a document of more than one operation, is never a persisted query`() {
        val mutation = assertThrows<IllegalArgumentException> { PersistedQuery.of("drop", "mutation drop { x }\n", "") }
        assertTrue(mutation.message!!.contains("only a query"), mutation.message)

        assertThrows<IllegalArgumentException> { PersistedQuery.of("two", "query a { x }\nquery b { y }\n", "") }
    }
}
