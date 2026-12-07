package com.repodatagraph.adapter.`in`.mcp

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

/**
 * A tool call made as the REST request it stands for (#31 FR3, ADR-0021): to this process's own port
 * on the loopback address, as the caller, so the policy, redaction and read-only guard that decide a
 * REST request decide the tool call too.
 */
class LoopbackGraphApiTest {
    private val mapper = jacksonObjectMapper()
    private val seen = mutableListOf<Map<String, String?>>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                seen +=
                    mapOf(
                        "method" to exchange.requestMethod,
                        "uri" to exchange.requestURI.toString(),
                        "authorization" to exchange.requestHeaders.getFirst("Authorization"),
                        "requestId" to exchange.requestHeaders.getFirst("X-Request-Id"),
                        "body" to exchange.requestBody.readAllBytes().decodeToString(),
                    )
                val pack = exchange.requestURI.path == "/api/v1/context-pack"
                val answer = (if (pack) "# Context pack\n" else """{"error":"policy denied"}""").toByteArray()
                exchange.responseHeaders.add("Content-Type", if (pack) "text/markdown;charset=UTF-8" else "application/json")
                if (pack) exchange.responseHeaders.add("X-Sdlc-Context-Manifest", "e30=")
                exchange.sendResponseHeaders(if (pack) 200 else 403, answer.size.toLong())
                exchange.responseBody.use { it.write(answer) }
            }
            start()
        }
    private val api = LoopbackGraphApi({ server.address.port }, mapper)

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `the call is sent to this process as the caller, and its answer comes back as it was`() {
        val caller = McpCaller(authorization = "Bearer t", subject = "copilot", kind = "agent", requestId = "r-1", remote = "10.0.0.1")

        val answer =
            api.call(ApiCall("POST", "/api/v1/nodes/Team", mapOf("key" to "a b"), mapOf("props" to mapOf("name" to "x"))), caller)

        assertEquals(403, answer.status)
        assertEquals("policy denied", answer.body.path("error").asText())
        assertEquals("POST", seen[0]["method"])
        assertEquals("/api/v1/nodes/Team?key=a%20b", seen[0]["uri"])
        assertEquals("Bearer t", seen[0]["authorization"])
        assertEquals("r-1", seen[0]["requestId"])
        assertEquals("""{"props":{"name":"x"}}""", seen[0]["body"])
    }

    @Test
    fun `an anonymous caller is sent without credentials`() {
        val caller = McpCaller(authorization = null, subject = "anonymous", kind = "anonymous", requestId = null, remote = null)

        api.call(ApiCall("GET", "/api/v1/ontology"), caller)

        assertEquals(null, seen[0]["authorization"])
    }

    @Test
    fun `a pack written as text comes back as its text, with the manifest header (#79)`() {
        val caller = McpCaller(authorization = "Bearer t", subject = "copilot", kind = "agent", requestId = null, remote = null)

        val answer = api.call(ApiCall("POST", "/api/v1/context-pack", body = mapOf("format" to "markdown")), caller)

        assertEquals(200, answer.status)
        assertEquals("# Context pack\n", answer.body.asText())
        assertEquals("e30=", answer.headers["X-Sdlc-Context-Manifest"])
    }
}
