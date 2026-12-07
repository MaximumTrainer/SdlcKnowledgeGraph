package com.repodatagraph.application.changefeed

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Where a webhook may point (#76, FR5). A subscription is a way to make the API send requests, so
 * unless the deployment says otherwise it may only reach a public address over https: never
 * loopback, a private or carrier-grade NAT range, link-local (a cloud's metadata service), unique-local
 * or multicast, however the name resolves, and never with credentials in the url. Checked when a
 * subscription is created and again before every delivery, since a name can resolve differently later.
 */
class WebhookTargetValidator(
    private val settings: ChangeFeedSettings,
    private val resolve: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
) {
    /** What is wrong with [url] as a webhook target, or nothing. */
    fun problems(url: String): List<String> {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
        val host = uri?.host?.removeSurrounding("[", "]")
        if (uri == null || host.isNullOrBlank() || uri.scheme == null) return listOf(NOT_A_URL)
        val problems = mutableListOf<String>()
        when (uri.scheme.lowercase()) {
            "https" -> Unit
            "http" -> if (!settings.allowInsecureTargets) problems += INSECURE
            else -> problems += INSECURE
        }
        if (uri.rawUserInfo != null) problems += CREDENTIALS
        if (!settings.allowPrivateTargets) problems += addressProblems(host)
        return problems
    }

    private fun addressProblems(host: String): List<String> {
        // A host that cannot be resolved is a problem to name, not an error: what failed is the url.
        val addresses = runCatching { resolve(host) }.getOrDefault(emptyList())
        return when {
            addresses.isEmpty() -> listOf(UNRESOLVED)
            addresses.any(::internal) -> listOf(PRIVATE)
            else -> emptyList()
        }
    }

    private fun internal(address: InetAddress): Boolean =
        address.isLoopbackAddress ||
            address.isAnyLocalAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress ||
            carrierGradeNat(address) ||
            uniqueLocal(address)

    /** 100.64.0.0/10, shared address space that is never on the public internet. */
    private fun carrierGradeNat(address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        val bytes = address.address
        val first = bytes[0].toInt() and BYTE
        val second = bytes[1].toInt() and BYTE
        return first == CGNAT_FIRST && second and CGNAT_MASK == CGNAT_SECOND
    }

    /** fc00::/7, IPv6's private addresses. */
    private fun uniqueLocal(address: InetAddress): Boolean =
        address is Inet6Address && (address.address[0].toInt() and ULA_MASK) == ULA_PREFIX

    companion object {
        const val NOT_A_URL = "url must be an absolute http(s) url"
        const val INSECURE = "url must use https"
        const val CREDENTIALS = "url must not carry credentials"
        const val UNRESOLVED = "url host does not resolve"
        const val PRIVATE = "url resolves to a private, loopback or link-local address"

        private const val BYTE = 0xff
        private const val CGNAT_FIRST = 100
        private const val CGNAT_SECOND = 64
        private const val CGNAT_MASK = 0xc0
        private const val ULA_MASK = 0xfe
        private const val ULA_PREFIX = 0xfc
    }
}
