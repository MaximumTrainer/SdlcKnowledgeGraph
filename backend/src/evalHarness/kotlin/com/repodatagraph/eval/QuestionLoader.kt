package com.repodatagraph.eval

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

/**
 * Reads the golden questions (#32 FR1), `eval/questions/<id>.yaml`, and the thresholds and baseline
 * beside them. A question's id is its file's name, so two files cannot claim one id.
 */
class QuestionLoader {
    private val yaml = ObjectMapper(YAMLFactory()).registerKotlinModule().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)

    /** Every question under [directory], ordered by id. */
    fun loadAll(directory: Path): List<Question> {
        check(Files.isDirectory(directory)) { "no question directory at $directory" }
        return Files
            .list(directory)
            .use { files ->
                files
                    .filter { it.extension == "yaml" || it.extension == "yml" }
                    .map { file ->
                        parse(Files.readString(file)).also {
                            check(it.id == file.nameWithoutExtension) { "question ${it.id} is in ${file.fileName}" }
                        }
                    }.toList()
            }.sortedBy { it.id }
    }

    fun parse(text: String): Question {
        val question = yaml.readValue<Question>(text)
        check(question.id.isNotBlank() && question.query.isNotBlank()) { "a question needs an id and a query" }
        val unknown = question.thresholds.keys - Scores.NAMES.toSet()
        check(unknown.isEmpty()) { "question ${question.id} names unknown metrics $unknown" }
        return question
    }

    /** `eval/thresholds.yaml`: a map of query type to its floors, and the global `latencyP95Ms`. */
    fun thresholds(file: Path): ThresholdConfig {
        val raw = yaml.readValue<Map<String, Any?>>(Files.readString(file))
        val latency = (raw[Scores.LATENCY_P95_MS] as? Number)?.toLong() ?: ThresholdConfig.DEFAULT_LATENCY_P95_MS
        val byType =
            raw
                .filterKeys { it != Scores.LATENCY_P95_MS }
                .mapValues { (type, floors) ->
                    val map = floors as? Map<*, *> ?: error("thresholds for $type must be a map")
                    map.entries.associate { (metric, value) ->
                        val name = metric.toString()
                        check(name in Scores.NAMES || name == Scores.LATENCY_P95_MS) { "thresholds for $type name unknown metric $name" }
                        name to (value as Number).toDouble()
                    }
                }
        return ThresholdConfig(byType, latency)
    }

    /** `eval/baseline.json`, or an empty baseline when there is none yet. */
    fun baseline(file: Path): Baseline =
        if (Files.isRegularFile(file)) ObjectMapper().registerKotlinModule().readValue(Files.readString(file)) else Baseline()
}
