package com.repodatagraph.application.contextpack

import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PropertyMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.time.Instant

/**
 * Every rendering of the golden packs is byte for byte the committed one (#79, FR8): the fixtures of
 * [PackFixtures] packed and written as `eval/golden/context-packs/<name>.<ext>` hold. A change to a
 * renderer, the ranking or the estimator changes them, and must update them in the same change:
 * `./gradlew test --tests '*ContextPackGoldenTest' -DupdateGolden=true` rewrites them.
 */
class ContextPackGoldenTest {
    data class Golden(
        val name: String,
        val request: PackRequest,
    ) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("goldens")
    fun `a golden pack is rendered byte for byte as committed, twice over`(golden: Golden) {
        val first = PackFixtures.payments().render(golden.request).body
        val second = PackFixtures.payments().render(golden.request).body
        assertEquals(first, second, "the same graph and request give the same bytes")

        val file = File(DIRECTORY, golden.name)
        if (UPDATE) {
            file.parentFile.mkdirs()
            file.writeText(first)
        }
        assertTrue(file.isFile, "${file.path} is missing; run with -DupdateGolden=true")
        assertEquals(file.readText(), first, "${file.path} differs; run with -DupdateGolden=true and commit the change")
    }

    companion object {
        private val DIRECTORY = File(System.getProperty("user.dir"), "../eval/golden/context-packs")
        private val UPDATE = System.getProperty("updateGolden") == "true"

        private val anchors = PackSelection.Anchors(listOf(PackFixtures.PAYMENTS))

        /** Before the fixture's dependency on legacy-billing ended. */
        private val BEFORE_RETIREMENT = Instant.parse("2026-09-02T00:00:00Z")

        @JvmStatic
        fun goldens(): List<Golden> =
            listOf(
                Golden("payments.md", PackRequest(anchors, PackBudget(maxTokens = 2000), 0.5, format = PackFormat.MARKDOWN)),
                Golden(
                    "payments-stubs.md",
                    PackRequest(anchors, PackBudget(maxNodes = 2), 0.5, PackInclude(stubs = true), PackFormat.MARKDOWN),
                ),
                Golden(
                    "payments-identity.md",
                    PackRequest(
                        anchors.copy(depth = 1),
                        PackBudget(maxNodes = 3),
                        0.0,
                        PackInclude(provenance = false, properties = PropertyMode.IDENTITY),
                        PackFormat.MARKDOWN,
                    ),
                ),
                Golden(
                    "payments-as-of.md",
                    PackRequest(anchors, PackBudget(maxBytes = 4096), 0.5, format = PackFormat.MARKDOWN, asOf = BEFORE_RETIREMENT),
                ),
                Golden(
                    "payments-change-impact.md",
                    PackRequest(
                        PackSelection.Template(NodeKey.parse(PackFixtures.PAYMENTS), "change-impact"),
                        PackBudget(maxTokens = 1000),
                        format = PackFormat.MARKDOWN,
                    ),
                ),
                Golden("payments.jsonld", PackRequest(anchors, PackBudget(maxTokens = 2000), 0.5, format = PackFormat.JSONLD)),
                Golden("payments.json", PackRequest(anchors, PackBudget(maxTokens = 4000), 0.5, format = PackFormat.JSON)),
            )
    }
}
