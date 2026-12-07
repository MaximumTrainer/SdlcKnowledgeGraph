package com.repodatagraph.adapter.`in`.graphql.agent

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.core.io.Resource

/**
 * The queries an agent may run (#31 FR2): `graphql/persisted-queries.json`, which
 * `generatePersistedQueryManifest` writes from the documents under `graphql/persisted/` and
 * `persistedQueryManifestCheck` holds to them. Nothing else runs on `/graphql/agent`.
 */
class PersistedQueries(
    queries: List<PersistedQuery>,
) {
    private val byId = queries.associateBy { it.id }
    private val byName = queries.associateBy { it.name }
    private val sorted = queries.sortedBy { it.name }

    fun all(): List<PersistedQuery> = sorted

    fun byName(name: String): PersistedQuery? = byName[name]

    /** The query [reference] names, by its hash or by its name. */
    fun find(reference: String): PersistedQuery? = byId[reference.lowercase()] ?: byName[reference]

    private data class Entry(
        val id: String,
        val name: String,
        val description: String = "",
        val document: String,
    )

    private data class Manifest(
        val queries: List<Entry>,
    )

    companion object {
        const val LOCATION = "classpath:graphql/persisted-queries.json"

        /** @throws IllegalStateException when an entry's id is not the hash of its document. */
        fun load(
            resource: Resource,
            objectMapper: ObjectMapper,
        ): PersistedQueries {
            val manifest = resource.inputStream.use { objectMapper.readValue<Manifest>(it) }
            return PersistedQueries(
                manifest.queries.map { entry ->
                    PersistedQuery.of(entry.name, entry.document, entry.description).also {
                        check(it.id == entry.id) {
                            "The persisted query ${entry.name} is listed as ${entry.id} but hashes to ${it.id}: " +
                                "run ./gradlew generatePersistedQueryManifest and commit the result"
                        }
                    }
                },
            )
        }
    }
}
