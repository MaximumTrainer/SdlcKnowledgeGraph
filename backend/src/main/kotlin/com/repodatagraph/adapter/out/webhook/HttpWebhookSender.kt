package com.repodatagraph.adapter.out.webhook

import com.repodatagraph.domain.port.out.WebhookResponse
import com.repodatagraph.domain.port.out.WebhookSender
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/**
 * Posts change feed batches to webhooks (#76, FR6) with the JDK's client. It never follows a
 * redirect - a receiver that moved is answered as a failure, rather than followed somewhere the
 * target checks never saw - and gives up after [timeout]. The body of the answer is discarded.
 */
class HttpWebhookSender(
    private val timeout: Duration,
    connectTimeout: Duration,
) : WebhookSender {
    private val client: HttpClient =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connectTimeout)
            .build()

    override fun post(
        url: String,
        body: ByteArray,
        headers: Map<String, String>,
    ): WebhookResponse {
        val request =
            HttpRequest
                .newBuilder(URI.create(url))
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
        return try {
            val response = client.send(request, HttpResponse.BodyHandlers.discarding())
            WebhookResponse(response.statusCode(), null)
        } catch (_: HttpTimeoutException) {
            WebhookResponse(null, "the receiver did not answer within $timeout")
        } catch (failed: IOException) {
            WebhookResponse(null, "the receiver could not be reached: ${failed.javaClass.simpleName}")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            WebhookResponse(null, "the delivery was interrupted")
        } catch (refused: IllegalArgumentException) {
            WebhookResponse(null, "the request could not be made: ${refused.message}")
        }
    }
}
