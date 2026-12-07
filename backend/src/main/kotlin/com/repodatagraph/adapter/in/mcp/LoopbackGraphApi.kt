package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.TextNode
import com.repodatagraph.observability.RequestIdFilter
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Makes a tool call as the REST request it stands for, to this process on the loopback address
 * (ADR-0021). The request carries the caller's own `Authorization` and request id, so it meets every
 * guard a request from the caller would: the token and the service principal registry, the read-only
 * guard, the authorisation policy and its redaction. Nothing an agent does through `/mcp` is decided
 * anywhere but where the same request over REST is.
 *
 * Never through a proxy: the address is this process's own.
 */
class LoopbackGraphApi(
    private val port: () -> Int,
    private val objectMapper: ObjectMapper,
    private val timeout: Duration = Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS),
) : GraphApi {
    private val client: HttpClient =
        HttpClient
            .newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(timeout)
            .version(HttpClient.Version.HTTP_1_1)
            .build()

    override fun call(
        call: ApiCall,
        caller: McpCaller,
    ): ApiAnswer {
        val query = call.query.entries.joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }
        val uri = URI.create("http://127.0.0.1:${port()}${call.path}" + if (query.isEmpty()) "" else "?$query")
        val body =
            call.body?.let { HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(it)) }
                ?: HttpRequest.BodyPublishers.noBody()
        val request =
            HttpRequest
                .newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json")
                .method(call.method, body)
                .apply {
                    if (call.body != null) header("Content-Type", "application/json")
                    caller.authorization?.let { header("Authorization", it) }
                    caller.requestId?.let { header(RequestIdFilter.HEADER, it) }
                }.build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        val text = response.body().orEmpty()
        val contentType =
            response
                .headers()
                .firstValue("Content-Type")
                .orElse("application/json")
                .lowercase()
        val json =
            when {
                text.isBlank() -> objectMapper.nullNode()
                !JSON.containsMatchIn(contentType) -> TextNode(text)
                else -> runCatching { objectMapper.readTree(text) }.getOrElse { TextNode(text) }
            }
        val headers =
            response
                .headers()
                .map()
                .filterValues { it.isNotEmpty() }
                .entries
                .associate { (name, values) -> canonical(name) to values.first() }
        return ApiAnswer(response.statusCode(), json, headers)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    /** A header's name as the API spells it, `X-Sdlc-Context-Manifest`, whatever case HTTP/1.1 brought it in. */
    private fun canonical(name: String): String = name.split('-').joinToString("-") { part -> part.replaceFirstChar { it.uppercase() } }

    private companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 30L

        /** A JSON body: `application/json`, or a `+json` type such as a JSON-LD pack's `application/ld+json`. */
        val JSON = Regex("""(^|/|\+)json\b""")
    }
}
