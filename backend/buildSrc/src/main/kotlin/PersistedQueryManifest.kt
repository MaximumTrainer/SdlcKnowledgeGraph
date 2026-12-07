import com.fasterxml.jackson.core.util.DefaultIndenter
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter
import com.fasterxml.jackson.core.util.Separators
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.security.MessageDigest

/**
 * The persisted query manifest (#31 FR2): every `graphql/persisted/<name>.graphql`, addressed by the
 * SHA-256 of its text with LF endings, so the id an agent sends is one anyone can compute from the
 * committed file. The description is the file's leading `#` comment; the operation must be a query
 * named for the file, so a name and an id always mean the same document.
 */
object PersistedQueryManifest {
    private val MAPPER: ObjectMapper =
        ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).setDefaultPrettyPrinter(
            DefaultPrettyPrinter()
                .withSeparators(Separators.createDefaultInstance().withObjectFieldValueSpacing(Separators.Spacing.AFTER))
                .withObjectIndenter(DefaultIndenter("  ", "\n"))
                .withArrayIndenter(DefaultIndenter("  ", "\n")),
        )

    private val OPERATION = Regex("""^\s*(query|mutation|subscription)\s+([_A-Za-z][_0-9A-Za-z]*)""", RegexOption.MULTILINE)

    fun json(directory: File): String {
        val files = directory.listFiles { file -> file.extension == "graphql" }.orEmpty().sortedBy { it.name }
        val queries = files.map(::entry)
        return MAPPER.writeValueAsString(linkedMapOf("queries" to queries)) + "\n"
    }

    private fun entry(file: File): Map<String, Any?> {
        val document = file.readText().replace("\r\n", "\n")
        val name = file.nameWithoutExtension
        val operations = OPERATION.findAll(document).toList()
        check(operations.size == 1) { "${file.name} must hold exactly one named operation, found ${operations.size}" }
        val (kind, operation) = operations.single().destructured
        check(kind == "query") { "${file.name} is a $kind: a persisted query may be only a query" }
        check(operation == name) { "${file.name} must name its operation '$name', not '$operation'" }
        val description =
            document
                .lineSequence()
                .takeWhile { it.startsWith("#") }
                .map { it.removePrefix("#").trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
        return linkedMapOf("id" to sha256(document), "name" to name, "description" to description, "document" to document)
    }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Writes the persisted query manifest from the query documents. */
abstract class PersistedQueryManifestTask : DefaultTask() {
    @get:InputDirectory
    abstract val queryDirectory: DirectoryProperty

    @get:OutputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun generate() {
        val target = manifest.get().asFile
        target.parentFile.mkdirs()
        target.writeText(PersistedQueryManifest.json(queryDirectory.get().asFile))
    }
}

/** Fails while the committed persisted query manifest is not what the query documents make. */
abstract class PersistedQueryManifestCheckTask : DefaultTask() {
    @get:InputDirectory
    abstract val queryDirectory: DirectoryProperty

    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun check() {
        val file = manifest.get().asFile
        val expected = PersistedQueryManifest.json(queryDirectory.get().asFile)
        check(file.exists() && file.readText().replace("\r\n", "\n") == expected) {
            "The persisted query manifest ${file.path} is stale. Run ./gradlew generatePersistedQueryManifest and commit the result."
        }
    }
}
