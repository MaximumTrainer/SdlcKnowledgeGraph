package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.repodatagraph.domain.model.ChangeFilters
import com.repodatagraph.domain.model.ChangeOp
import com.repodatagraph.domain.model.EnvironmentTier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `watch_changes` (#76, FR8): a page of the change feed as the agent's own subject, the REST read
 * `GET /api/v1/changes` it stands for, answered as `{events, nextCursor, latestSequence}` so an agent
 * keeps the cursor and asks again; and an expired cursor as an error that says where to resync from.
 */
class WatchChangesToolTest {
    private val mapper = jacksonObjectMapper()
    private val sent = mutableListOf<ApiCall>()
    private var answer = ApiAnswer(200, mapper.readTree("{}"))
    private val calls =
        McpToolCalls({ call, _ ->
            sent += call
            answer
        }, mapper)
    private val caller = McpCaller(authorization = "Bearer t", subject = "copilot", kind = "agent", requestId = null, remote = null)

    @Test
    fun `the tool is a page of the feed, from the cursor and with the filters given`() {
        calls.call(
            "watch_changes",
            mapOf(
                "cursor" to 12,
                "types" to listOf("Repository", "Service"),
                "keyPrefix" to "github.com/acme/",
                "limit" to 50,
            ),
            caller,
        )

        assertEquals(
            listOf(
                ApiCall(
                    "GET",
                    "/api/v1/changes",
                    mapOf("cursor" to "12", "types" to "Repository,Service", "keyPrefix" to "github.com/acme/", "limit" to "50"),
                ),
            ),
            sent,
        )
    }

    @Test
    fun `an agent waiting for a work item to go live narrows the page by event kind and tier (#89)`() {
        calls.call(
            "watch_changes",
            mapOf("ops" to listOf("work_item.live", "work_item.regressed"), "environmentTiers" to listOf("production")),
            caller,
        )

        assertEquals(
            listOf(
                ApiCall(
                    "GET",
                    "/api/v1/changes",
                    mapOf("ops" to "work_item.live,work_item.regressed", "environmentTiers" to "production"),
                ),
            ),
            sent,
        )
    }

    @Test
    fun `the manifest offers exactly the event kinds and tiers the feed knows, so neither drifts (#89)`() {
        val manifest = mapper.readTree(javaClass.getResource("/mcp/tools.json"))
        val properties =
            manifest
                .path("tools")
                .first { it.path("name").asText() == "watch_changes" }
                .path("inputSchema")
                .path("properties")

        val ops =
            properties
                .path("ops")
                .path("items")
                .path("enum")
                .map { it.asText() }
                .toSet()
        val tiers =
            properties
                .path("environmentTiers")
                .path("items")
                .path("enum")
                .map { it.asText() }
                .toSet()

        assertEquals(ops.filter { ChangeFilters.isKnownOp(it) }.toSet(), ops)
        assertTrue(ChangeOp.entries.all { it.wireName in ops }, ops.toString())
        assertEquals(EnvironmentTier.entries.map { it.wire }.toSet(), tiers)
    }

    @Test
    fun `with no arguments it is the latest page`() {
        calls.call("watch_changes", emptyMap(), caller)

        assertEquals(listOf(ApiCall("GET", "/api/v1/changes")), sent)
    }

    @Test
    fun `the answer is the events and the cursor to ask from next`() {
        answer =
            ApiAnswer(
                200,
                mapper.readTree(
                    """{"items": [{"sequence": 13, "op": "node.created", "targetType": "Repository", "targetKey": "github.com/acme/web"}],
                       "nextCursor": 13, "latestSequence": 20, "oldestSequence": 1, "truncatedByPolicy": 1}""",
                ),
            )

        val outcome = calls.call("watch_changes", mapOf("cursor" to 12), caller)

        assertFalse(outcome.isError, outcome.text)
        val result = outcome.result!!
        assertEquals("github.com/acme/web", result.path("events")[0].path("targetKey").asText())
        assertEquals(13, result.path("nextCursor").asLong())
        assertEquals(20, result.path("latestSequence").asLong())
        assertEquals(1, result.path("truncatedByPolicy").asInt())
        assertTrue(result.path("items").isMissingNode, "the page is answered as events, not items")
    }

    @Test
    fun `an expired cursor is an error naming where to resync from`() {
        answer = ApiAnswer(410, mapper.readTree("""{"error": "cursor expired", "oldestSequence": 100}"""))

        val outcome = calls.call("watch_changes", mapOf("cursor" to 50), caller)

        assertTrue(outcome.isError)
        assertEquals("cursor_expired", outcome.outcome)
        assertTrue(outcome.text.startsWith("cursor_expired: resync from 100"), outcome.text)
    }
}
