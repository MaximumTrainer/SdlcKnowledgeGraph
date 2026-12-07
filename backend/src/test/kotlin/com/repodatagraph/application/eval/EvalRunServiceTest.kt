package com.repodatagraph.application.eval

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.domain.model.EvalRun
import com.repodatagraph.domain.port.out.EvalRunStore
import com.repodatagraph.observability.EvalMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant

/** A published report is kept as an EvalRun with its scores, and refreshes the gauges (#32 FR8, FR10). */
class EvalRunServiceTest {
    private val store = mock<EvalRunStore>()
    private val metrics = mock<EvalMetrics>()
    private val objectMapper = ObjectMapper()
    private val service = EvalRunService(store, metrics, objectMapper)

    private val report =
        mapOf(
            "runAt" to "2026-12-01T10:00:00Z",
            "gitSha" to "9fceb02d",
            "ontologyVersion" to "1.15.0",
            "policyRevision" to "sdlc-authz-1.4.0",
            "passed" to true,
            "overall" to mapOf("precision" to 1.0, "recall" to 0.9, "f1" to 0.95, "latencyP95Ms" to 120, "questions" to 25),
            "byType" to mapOf("blastRadius" to mapOf("recall" to 0.85, "questions" to 8)),
            "questions" to listOf(mapOf("id" to "q-1")),
            "failures" to emptyList<Any>(),
        )

    @Test
    fun `a report is kept whole, with its scores beside it`() {
        val run = service.record(report)

        val saved = argumentCaptor<EvalRun>()
        verify(store).save(saved.capture())
        assertEquals(run, saved.firstValue)
        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), run.runAt)
        assertEquals("9fceb02d", run.gitSha)
        assertTrue(run.passed)
        assertEquals(mapOf("precision" to 1.0, "recall" to 0.9, "f1" to 0.95), run.overall, "latency and counts stay in the report")
        assertEquals(mapOf("blastRadius" to mapOf("recall" to 0.85)), run.byType)
        assertEquals(
            "q-1",
            objectMapper
                .readTree(run.report)
                .path("questions")
                .first()
                .path("id")
                .asText(),
        )
        verify(metrics).refresh(run)
    }

    @Test
    fun `a report that does not say when it ran or of which commit is refused`() {
        assertThrows<IllegalArgumentException> { service.record(report - "runAt") }
        assertThrows<IllegalArgumentException> { service.record(report - "gitSha") }
    }

    @Test
    fun `the latest and the recent runs are the store's`() {
        whenever(store.latest()).thenReturn(null)
        whenever(store.recent(3)).thenReturn(emptyList())

        assertEquals(null, service.latest())
        assertEquals(emptyList<EvalRun>(), service.runs(3))
    }
}
