package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.model.EvalRun
import com.repodatagraph.domain.port.`in`.EvalRunUseCase
import org.junit.jupiter.api.Test
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * The answer-quality harness's published runs (#32 FR8): the latest report as the harness wrote it,
 * 404 while none has been published, and the history of runs, newest first, bounded by `limit`.
 */
@WebMvcTest(EvalController::class)
class EvalControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var runs: EvalRunUseCase

    private val report =
        """
        {"runAt":"2026-12-01T10:00:00Z","gitSha":"9fceb02d","ontologyVersion":"1.15.0","policyRevision":"sdlc-authz-1.4.0",
         "passed":false,"overall":{"precision":0.95,"recall":0.9,"f1":0.92},
         "byType":{"blastRadius":{"precision":0.9,"recall":0.85,"f1":0.87,"latencyP95Ms":120,"questions":8}},
         "questions":[{"id":"q-blast-radius-payments-lambda","query":"blastRadius","passed":false,"recall":0.67,
           "missing":["CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"],"unexpected":[],
           "failures":[{"reason":"below threshold","detail":"recall 0.67 < 0.90"}]}],
         "failures":[{"reason":"below threshold","question":"q-blast-radius-payments-lambda","type":"blastRadius"}]}
        """.trimIndent()

    private fun run(id: String = "run-1") =
        EvalRun(
            id = id,
            runAt = Instant.parse("2026-12-01T10:00:00Z"),
            gitSha = "9fceb02d",
            ontologyVersion = "1.15.0",
            policyRevision = "sdlc-authz-1.4.0",
            passed = false,
            overall = mapOf("precision" to 0.95, "recall" to 0.9, "f1" to 0.92),
            byType = mapOf("blastRadius" to mapOf("precision" to 0.9, "recall" to 0.85, "f1" to 0.87)),
            report = report,
        )

    @Test
    fun `the latest report is answered as the harness wrote it, with its run's id`() {
        whenever(runs.latest()).thenReturn(run())

        mockMvc
            .perform(get("/api/v1/eval/latest"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value("run-1"))
            .andExpect(jsonPath("$.overall.f1").value(0.92))
            .andExpect(jsonPath("$.byType.blastRadius.recall").value(0.85))
            .andExpect(jsonPath("$.questions[0].missing[0]").value("CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"))
            .andExpect(jsonPath("$.failures[0].question").value("q-blast-radius-payments-lambda"))
    }

    @Test
    fun `no published run is a 404`() {
        whenever(runs.latest()).thenReturn(null)

        mockMvc
            .perform(get("/api/v1/eval/latest"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("no eval run has been published"))
    }

    @Test
    fun `the runs are listed newest first with their scores, twenty by default`() {
        whenever(runs.runs(20)).thenReturn(listOf(run("run-2"), run("run-1")))

        mockMvc
            .perform(get("/api/v1/eval/runs"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value("run-2"))
            .andExpect(jsonPath("$.items[0].runAt").value("2026-12-01T10:00:00Z"))
            .andExpect(jsonPath("$.items[0].passed").value(false))
            .andExpect(jsonPath("$.items[0].overall.f1").value(0.92))
            .andExpect(jsonPath("$.items[0].byType.blastRadius.recall").value(0.85))
            .andExpect(jsonPath("$.items[0].report").doesNotExist())
            .andExpect(jsonPath("$.items[1].id").value("run-1"))
    }

    @Test
    fun `the limit is honoured and bounded`() {
        whenever(runs.runs(5)).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/eval/runs").param("limit", "5")).andExpect(status().isOk).andExpect(jsonPath("$.items").isEmpty)
        verify(runs).runs(5)
    }

    @Test
    fun `a limit outside 1 to 100 is refused`() {
        listOf("0", "101", "ten").forEach { limit ->
            mockMvc
                .perform(get("/api/v1/eval/runs").param("limit", limit))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.errors[0].field").value("limit"))
        }
        verifyNoInteractions(runs)
    }
}
