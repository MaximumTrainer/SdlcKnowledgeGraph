package com.repodatagraph.application.changefeed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Where a webhook may point (#76, FR5): https only, and never at an address inside the network the
 * API runs in - loopback, private, link-local (a cloud's metadata service), carrier-grade NAT or
 * unique-local - however its name resolves, unless the deployment says otherwise. A subscription is
 * a way to make the API send requests, so without this it is a way into the network behind it.
 */
class WebhookTargetValidatorTest {
    private val public = listOf(InetAddress.getByName("93.184.216.34"))

    private fun validator(
        allowPrivate: Boolean = false,
        allowInsecure: Boolean = false,
        resolve: (String) -> List<InetAddress> = { public },
    ) = WebhookTargetValidator(ChangeFeedSettings(allowPrivateTargets = allowPrivate, allowInsecureTargets = allowInsecure), resolve)

    @Test
    fun `an https url on a public address is fine`() {
        assertEquals(emptyList<String>(), validator().problems("https://hooks.example.com/sdlc"))
    }

    @Test
    fun `plain http is refused unless the deployment allows it`() {
        assertEquals(listOf("url must use https"), validator().problems("http://hooks.example.com/sdlc"))
        assertEquals(emptyList<String>(), validator(allowInsecure = true).problems("http://hooks.example.com/sdlc"))
    }

    @Test
    fun `something that is not a url is refused`() {
        assertTrue(validator().problems("not a url").isNotEmpty())
        assertTrue(validator().problems("ftp://hooks.example.com").isNotEmpty())
        assertTrue(validator().problems("https://user:password@hooks.example.com/").isNotEmpty(), "credentials in a url")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254",
            "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1",
        ],
    )
    fun `an address inside the network is refused, however the name resolves`(address: String) {
        val problems = validator(resolve = { listOf(InetAddress.getByName(address)) }).problems("https://innocent.example.com/hook")

        assertEquals(listOf("url resolves to a private, loopback or link-local address"), problems)
    }

    @Test
    fun `one private address among several is enough to refuse`() {
        val problems = validator(resolve = { public + InetAddress.getByName("10.0.0.1") }).problems("https://mixed.example.com/")

        assertEquals(1, problems.size)
    }

    @Test
    fun `a private target is allowed when the deployment says so`() {
        val problems =
            validator(
                allowPrivate = true,
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
            ).problems("https://localhost/")

        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `a name that does not resolve is refused`() {
        val problems = validator(resolve = { throw UnknownHostException(it) }).problems("https://nowhere.invalid/")

        assertEquals(listOf("url host does not resolve"), problems)
    }
}
