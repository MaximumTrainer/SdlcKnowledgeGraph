package com.repodatagraph.acceptance.support

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.stream.Stream

/** One message of a Server-Sent Events stream: its id, its event name and its data, or a comment. */
data class SseMessage(
    val id: String?,
    val event: String?,
    val data: String,
    val comment: String? = null,
)

/**
 * A Server-Sent Events client of the change stream (#76, FR4), reading the response a line at a
 * time on a thread of its own, as a browser's EventSource would, and handing each message to the
 * scenario as it is parsed. Closing it drops the connection, which is how a scenario simulates one
 * dropping.
 */
class ChangeStreamClient(
    url: String,
    headers: Map<String, String>,
) : AutoCloseable {
    private val messages = LinkedBlockingQueue<SseMessage>()
    private val ended = CompletableFuture<Unit>()
    private val client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
    private val response: CompletableFuture<HttpResponse<Stream<String>>>

    @Volatile
    private var status: Int? = null

    @Volatile
    private var body: Stream<String>? = null

    init {
        val request = HttpRequest.newBuilder(URI.create(url)).header("Accept", "text/event-stream")
        headers.forEach { (name, value) -> request.header(name, value) }
        response =
            client
                .sendAsync(request.GET().build(), HttpResponse.BodyHandlers.ofLines())
                .whenComplete { answered, _ ->
                    status = answered?.statusCode()
                    if (answered == null) {
                        ended.complete(Unit)
                    } else {
                        body = answered.body()
                        Thread { read(answered.body()) }.apply { isDaemon = true }.start()
                    }
                }
    }

    private fun read(lines: Stream<String>) {
        val pending = Pending()
        try {
            lines.forEach { line -> pending.take(line)?.let(messages::add) }
        } catch (
            @Suppress("TooGenericExceptionCaught") _: RuntimeException,
        ) {
            // The connection was closed under the reader: the stream has ended either way.
        } finally {
            ended.complete(Unit)
        }
    }

    /** The message being read, line by line, until the blank line that ends it. */
    private class Pending {
        private var id: String? = null
        private var event: String? = null
        private val data = StringBuilder()

        /** The message [line] completes, a comment, or null while one is still being read. */
        fun take(line: String): SseMessage? =
            when {
                line.isEmpty() -> complete()
                line.startsWith(":") -> SseMessage(null, null, "", comment = line.removePrefix(":").trim())
                else -> {
                    when {
                        line.startsWith("id:") -> id = line.removePrefix("id:").trim()
                        line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> data.append(line.removePrefix("data:").removePrefix(" ")).append('\n')
                    }
                    null
                }
            }

        private fun complete(): SseMessage? {
            val message = if (data.isNotEmpty() || event != null) SseMessage(id, event, data.toString().removeSuffix("\n")) else null
            id = null
            event = null
            data.clear()
            return message
        }
    }

    /** The response's status, once it has answered. */
    fun status(): Int? {
        runCatching { response.get(TIMEOUT.seconds, TimeUnit.SECONDS) }
        return status
    }

    /** The next event (not a comment) within [timeout], or null. */
    fun nextEvent(timeout: Duration = TIMEOUT): SseMessage? {
        val deadline = System.nanoTime() + timeout.toNanos()
        var message: SseMessage? = null
        var left = timeout.toNanos()
        while (message == null && left > 0) {
            message = messages.poll(left, TimeUnit.NANOSECONDS)?.takeIf { it.comment == null }
            left = deadline - System.nanoTime()
        }
        return message
    }

    /** True when the server closed the stream within [timeout]. */
    fun endsWithin(timeout: Duration = TIMEOUT): Boolean = runCatching { ended.get(timeout.toMillis(), TimeUnit.MILLISECONDS) }.isSuccess

    override fun close() {
        response.cancel(true)
        // Closing the body is what drops the connection: the server sees the client go.
        runCatching { body?.close() }
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
