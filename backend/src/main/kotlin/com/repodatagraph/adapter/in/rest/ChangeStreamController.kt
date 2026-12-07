package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.model.ChangeQuery
import com.repodatagraph.domain.port.out.CurrentSubject
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/**
 * `GET /api/v1/changes/stream` (#76, FR4): the change feed as Server-Sent Events, from after
 * `Last-Event-ID` when a client reconnects, else after `cursor`, else from the head, with the filters
 * a page takes. The stream itself is [ChangeStreams]'.
 */
@RestController
@Tag(name = "Change feed", description = "The graph's changes, in order, as a page, a stream or webhooks")
class ChangeStreamController(
    private val streams: ChangeStreams,
    private val subjects: CurrentSubject,
) {
    @GetMapping("/api/v1/changes/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    @Operation(
        summary = "Follow the graph's changes as Server-Sent Events",
        description =
            "Each change as an event whose id is its sequence, whose name is its op and whose data is the change as a page " +
                "carries it, filtered as a page is and by the policy as the reader. Reconnect with `Last-Event-ID` to resume " +
                "after the last event received. A `: heartbeat` comment keeps a quiet stream open; at the stream's maximum " +
                "duration a `reconnect` event asks the client to connect again (and be authorised again); a client further " +
                "behind than the stream allows receives `lagged` naming `oldestAvailable`, and should page to catch up. A " +
                "cursor older than the log is 410 before the stream opens.",
    )
    @Suppress("LongParameterList") // One per filter the feed takes.
    fun stream(
        @Parameter(description = "The sequence of the last event the client received, as SSE sends it on reconnecting")
        @RequestHeader(name = "Last-Event-ID", required = false) lastEventId: String?,
        @Parameter(description = "The sequence to stream after, when there is no Last-Event-ID; the head when neither")
        @RequestParam(required = false) cursor: Long?,
        @RequestParam(required = false) since: String?,
        @RequestParam(required = false) types: String?,
        @RequestParam(required = false) edgeTypes: String?,
        @RequestParam(required = false) keyPrefix: String?,
        @RequestParam(required = false) nodeId: String?,
        @RequestParam(required = false) depth: Int?,
        @RequestParam(required = false) ops: String?,
        @RequestParam(required = false) environmentTiers: String?,
    ): SseEmitter {
        val resumed =
            lastEventId?.takeIf { it.isNotBlank() }?.let {
                it.trim().toLongOrNull() ?: throw InvalidQueryParameterException(LAST_EVENT_ID, "Last-Event-ID must be a sequence")
            }
        val query =
            ChangeQuery(
                cursor = ChangeParameters.cursor(resumed, LAST_EVENT_ID) ?: ChangeParameters.cursor(cursor, "cursor"),
                since = if (resumed == null && cursor == null) ChangeParameters.since(since) else null,
                filters = ChangeParameters.filters(types, edgeTypes, keyPrefix, nodeId, depth, ops, environmentTiers),
            )
        return streams.open(subjects.current(), query)
    }

    private companion object {
        const val LAST_EVENT_ID = "Last-Event-ID"
    }
}
