import com.fasterxml.jackson.databind.ObjectMapper
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest

/**
 * The persisted query manifest (#31 FR2): every `graphql/persisted/<name>.graphql` addressed by the
 * SHA-256 of its text, so the id an agent sends is one anyone can compute from the file, and a check
 * that fails while the committed manifest is not what the files make.
 */
class PersistedQueryManifestTest {
    @TempDir
    lateinit var projectDir: File

    private val mapper = ObjectMapper()

    private val whoOwns =
        """
        |# Who owns a node, and the path that says so.
        |# Inherited through what it belongs to.
        |query whoOwns(${'$'}nodeId: ID!) {
        |  owners(nodeId: ${'$'}nodeId) {
        |    owners { confidence }
        |  }
        |}
        """.trimMargin() + "\n"

    private fun queries(vararg files: Pair<String, String>): File {
        val dir = projectDir.resolve("persisted").apply { mkdirs() }
        files.forEach { (name, text) -> dir.resolve(name).writeText(text) }
        return dir
    }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `each query is addressed by the hash of its text, with its name and leading comment as description`() {
        val manifest = mapper.readTree(PersistedQueryManifest.json(queries("whoOwns.graphql" to whoOwns)))

        val entry = manifest.path("queries").single()
        assertEquals(sha256(whoOwns), entry.path("id").asText())
        assertEquals("whoOwns", entry.path("name").asText())
        assertEquals("Who owns a node, and the path that says so. Inherited through what it belongs to.", entry.path("description").asText())
        assertEquals(whoOwns, entry.path("document").asText())
    }

    @Test
    fun `a file written with CRLF endings hashes as the same query`() {
        val manifest = mapper.readTree(PersistedQueryManifest.json(queries("whoOwns.graphql" to whoOwns.replace("\n", "\r\n"))))

        assertEquals(sha256(whoOwns), manifest.path("queries").single().path("id").asText())
    }

    @Test
    fun `queries are listed in name order, so the manifest is the same bytes on every machine`() {
        val dir = queries("b.graphql" to "query b { x }\n", "a.graphql" to "query a { x }\n")

        val names = mapper.readTree(PersistedQueryManifest.json(dir)).path("queries").map { it.path("name").asText() }

        assertEquals(listOf("a", "b"), names)
        assertEquals(PersistedQueryManifest.json(dir), PersistedQueryManifest.json(dir))
    }

    @Test
    fun `a file whose operation is not named for it, or is not a query, is refused`() {
        val misnamed = assertThrows<IllegalStateException> { PersistedQueryManifest.json(queries("findNode.graphql" to "query other { x }\n")) }
        assertTrue(misnamed.message!!.contains("findNode.graphql"), misnamed.message)

        projectDir.resolve("persisted").deleteRecursively()
        val mutation = assertThrows<IllegalStateException> { PersistedQueryManifest.json(queries("drop.graphql" to "mutation drop { x }\n")) }
        assertTrue(mutation.message!!.contains("only a query"), mutation.message)
    }

    @Test
    fun `the check fails while the manifest is stale and passes once it is regenerated`() {
        val dir = queries("whoOwns.graphql" to whoOwns)
        val manifest = projectDir.resolve("out/persisted-queries.json")
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        val generate = project.tasks.register("generate", PersistedQueryManifestTask::class.java).get()
        generate.queryDirectory.set(dir)
        generate.manifest.set(manifest)
        generate.generate()

        val check = project.tasks.register("check1", PersistedQueryManifestCheckTask::class.java).get()
        check.queryDirectory.set(dir)
        check.manifest.set(manifest)
        assertDoesNotThrow { check.check() }

        dir.resolve("findNode.graphql").writeText("query findNode { x }\n")
        val failure = assertThrows<IllegalStateException> { check.check() }
        assertTrue(failure.message!!.contains("generatePersistedQueryManifest"), failure.message)
    }
}
