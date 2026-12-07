package com.repodatagraph.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A derived event's id (#89, FR2): `sha256(kind, workItemUri, changeSha, deploymentId)`, the same
 * for the same four facts whenever and however often they are derived, so the feed keeps one.
 */
class DerivedEventIdTest {
    private val deployment = "Deployment:acme/payments:1.4.0#production#1789297200"

    @Test
    fun `the same facts always make the same id, as 64 lower-case hex digits`() {
        val first = DerivedEventId.of("work_item.live", "chorus://task/01JABC", "a1b2c3", deployment)
        val again = DerivedEventId.of("work_item.live", "chorus://task/01JABC", "a1b2c3", deployment)

        assertEquals(first, again)
        assertTrue(first.matches(Regex("^[0-9a-f]{64}$")), first)
    }

    @Test
    fun `it is the sha256 of the four facts, each ended by a unit separator`() {
        val expected =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest("work_item.live\u001Fchorus://task/01JABC\u001Fa1b2c3\u001F$deployment\u001F".toByteArray())
                .joinToString("") { "%02x".format(it) }

        assertEquals(expected, DerivedEventId.of("work_item.live", "chorus://task/01JABC", "a1b2c3", deployment))
    }

    @Test
    fun `any one fact changing changes the id`() {
        val base = DerivedEventId.of("work_item.live", "chorus://task/01JABC", "a1b2c3", deployment)

        assertNotEquals(base, DerivedEventId.of("work_item.regressed", "chorus://task/01JABC", "a1b2c3", deployment))
        assertNotEquals(base, DerivedEventId.of("work_item.live", "chorus://task/01JABD", "a1b2c3", deployment))
        assertNotEquals(base, DerivedEventId.of("work_item.live", "chorus://task/01JABC", "a1b2c4", deployment))
        assertNotEquals(base, DerivedEventId.of("work_item.live", "chorus://task/01JABC", "a1b2c3", "$deployment-2"))
    }

    @Test
    fun `facts that only run together differently do not collide`() {
        assertNotEquals(
            DerivedEventId.of("deployment.failed", "ab", "c", deployment),
            DerivedEventId.of("deployment.failed", "a", "bc", deployment),
        )
    }

    @Test
    fun `an event about a deployment alone leaves the work item and change empty`() {
        assertEquals(
            DerivedEventId.of("deployment.failed", "", "", deployment),
            DerivedEventId.of("deployment.failed", null, null, deployment),
        )
    }
}
