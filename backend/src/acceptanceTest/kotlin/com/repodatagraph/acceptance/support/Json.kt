package com.repodatagraph.acceptance.support

import com.fasterxml.jackson.databind.JsonNode

/**
 * Whether a field actually says something.
 *
 * Worth a named function because the obvious spelling is wrong in a way that never fails: `asText()`
 * on a JSON null returns the string `"null"`, which is not blank, so `path(x).asText().isNotBlank()`
 * reports every null field as present. An assertion written that way passes whether or not the thing
 * it is checking happened - which is how a tombstone test can go green against a node whose validity
 * was never closed.
 */
fun JsonNode.says(field: String): Boolean = hasNonNull(field) && path(field).asText().isNotBlank()

private val INDEX = Regex("""\[(\d+)]$""")

/** The node at a dotted [path], where a segment may end in `[i]` to index an array; missing when absent. */
fun JsonNode.dig(path: String): JsonNode =
    path.split('.').fold(this) { node, segment ->
        val index = INDEX.find(segment)
        if (index == null) node.path(segment) else node.path(segment.substringBefore('[')).path(index.groupValues[1].toInt())
    }
