package com.repodatagraph.acceptance

import com.repodatagraph.acceptance.support.FakeItsmConnectorConfig
import com.repodatagraph.acceptance.support.GraphStoreFaults
import com.repodatagraph.acceptance.support.RecordingFactStore
import com.repodatagraph.support.Neo4jTestcontainersConfig
import com.repodatagraph.support.TestPrincipalConfig
import com.repodatagraph.support.connector.FakeConnectorConfig
import com.repodatagraph.support.connector.FakeGitHubConfig
import com.repodatagraph.support.connector.FakeServiceNowConfig
import io.cucumber.spring.CucumberContextConfiguration
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * Boots the real application on a random port, backed by a Testcontainers Neo4j, once per
 * acceptance-test run. Cucumber shares this Spring context across all scenarios.
 *
 * The scenarios here are about the graph, not about signing in, so every request is made as the
 * fixed test principal ([TestPrincipalConfig], #118) through the real security chain. The login itself
 * is the auth suite's (auth/authentication.feature), against a real Keycloak.
 */
@CucumberContextConfiguration
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "sdlc.auth.issuer-uri=${TestPrincipalConfig.ISSUER}",
        "sdlc.auth.jwk-set-uri=${TestPrincipalConfig.JWK_SET_URI}",
    ],
)
@Import(
    Neo4jTestcontainersConfig::class,
    FakeConnectorConfig::class,
    FakeItsmConnectorConfig::class,
    FakeGitHubConfig::class,
    FakeServiceNowConfig::class,
    GraphStoreFaults::class,
    RecordingFactStore::class,
    TestPrincipalConfig::class,
)
@ActiveProfiles("test")
// Spring Boot turns metric export off in tests unless asked, and metrics.feature scrapes it.
@AutoConfigureObservability
// Cucumber instantiates this class to build the context, so it cannot become an object however few
// members it has - and `@DynamicPropertySource` is only discovered on the context configuration class.
@Suppress("UtilityClassWithPublicConstructor")
class CucumberSpringConfig {
    companion object {
        /** A fake's port is only known once it has started, so each connector is told here. */
        @JvmStatic
        @DynamicPropertySource
        fun fakes(registry: DynamicPropertyRegistry) {
            registry.add("connectors.github.base-url") { FakeGitHubConfig.baseUrl }
            registry.add("connectors.servicenow.instance-url") { FakeServiceNowConfig.baseUrl }
        }
    }
}
