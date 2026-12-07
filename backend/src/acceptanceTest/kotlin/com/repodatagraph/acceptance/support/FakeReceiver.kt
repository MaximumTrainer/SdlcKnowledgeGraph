package com.repodatagraph.acceptance.support

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.any
import com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import com.github.tomakehurst.wiremock.stubbing.Scenario
import com.github.tomakehurst.wiremock.verification.LoggedRequest

/**
 * The webhook receiver a change feed subscription delivers to (#76, FR6): a WireMock server on a
 * port the operating system picks, scripted per scenario to answer the way a receiver would - fail
 * once and then accept, or keep failing.
 *
 * One for the whole run, as the fake GitHub is, and reset before each scenario that scripts it.
 */
object FakeReceiver {
    const val PATH = "/hooks/sdlc"

    private val server: WireMockServer = WireMockServer(options().dynamicPort()).apply { start() }

    /** Where a subscription points: plain http on loopback, which the test profile allows. */
    val url: String get() = "http://localhost:${server.port()}$PATH"

    fun reset() {
        server.resetAll()
        answer(200)
    }

    /** Every request answered with [status]. */
    fun answer(status: Int) {
        server.resetMappings()
        server.stubFor(any(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(status)))
    }

    /** The first request answered with [status], every later one with 200. */
    fun failFirst(status: Int) {
        server.resetMappings()
        server.stubFor(
            any(urlPathEqualTo(PATH))
                .inScenario(FLAKY)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(status))
                .willSetStateTo(RECOVERED),
        )
        server.stubFor(
            any(urlPathEqualTo(PATH))
                .inScenario(FLAKY)
                .whenScenarioStateIs(RECOVERED)
                .willReturn(aResponse().withStatus(200)),
        )
    }

    fun requests(): List<LoggedRequest> = server.findAll(anyRequestedFor(urlPathEqualTo(PATH)))

    /** Each request the receiver answered, oldest first, with the status it answered. */
    fun answered(): List<Pair<LoggedRequest, Int>> =
        server.allServeEvents
            .sortedBy { it.request.loggedDate }
            .map { it.request to it.response.status }

    private const val FLAKY = "flaky receiver"
    private const val RECOVERED = "recovered"
}
