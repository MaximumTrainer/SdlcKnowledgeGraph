package com.repodatagraph.domain.port.out

/** Posts a webhook body (#76, FR6). It never follows a redirect, and never throws for a failure. */
fun interface WebhookSender {
    fun post(
        url: String,
        body: ByteArray,
        headers: Map<String, String>,
    ): WebhookResponse
}

/** What a post came to: the receiver's status, or null and why when it could not be reached. */
data class WebhookResponse(
    val status: Int?,
    val error: String?,
) {
    val delivered: Boolean get() = status != null && status in SUCCESS

    private companion object {
        val SUCCESS = 200..299
    }
}
