package com.repodatagraph.adapter.`in`.rest

import com.repodatagraph.domain.exception.EdgeNotAllowedException
import com.repodatagraph.domain.exception.FactAlreadyAssertedException
import com.repodatagraph.domain.exception.NodeTypeNotFoundException
import com.repodatagraph.domain.exception.PreviouslyRejectedException
import com.repodatagraph.domain.exception.PropertyError
import com.repodatagraph.domain.exception.ProposalCannotApplyException
import com.repodatagraph.domain.exception.ProposalDecidedException
import com.repodatagraph.domain.exception.ProposalExistsException
import com.repodatagraph.domain.exception.ProposalNotFoundException
import com.repodatagraph.domain.exception.ProposalValidationException
import com.repodatagraph.domain.model.AppliedFact
import com.repodatagraph.domain.model.ChangedEdge
import com.repodatagraph.domain.model.Proposal
import com.repodatagraph.domain.model.ProposalDecision
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalListQuery
import com.repodatagraph.domain.model.ProposalPage
import com.repodatagraph.domain.model.ProposalPayload
import com.repodatagraph.domain.model.ProposalStatus
import com.repodatagraph.domain.model.ProposalSubmission
import com.repodatagraph.domain.port.`in`.ProposalUseCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

/**
 * The HTTP contract of the proposal queue (#74, ADR-0025): what an agent submits and is answered,
 * how a curator decides, and every refusal's shape. A refused payload is answered with exactly the
 * body the direct write would have had (`edge not allowed`, `errors`, `unknown node type`), so an
 * agent handles a refused proposal as it handles a refused write. The use case is mocked.
 */
@WebMvcTest(ProposalController::class)
class ProposalControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var useCase: ProposalUseCase

    private val pending =
        Proposal(
            id = ID,
            kind = ProposalKind.EDGE,
            payload =
                ProposalPayload(
                    type = "DEPENDS_ON",
                    props = mapOf("kind" to "library", "manifest" to "build.gradle.kts"),
                    fromId = "Repository:github.com/acme/payments",
                    toId = "Repository:github.com/acme/shared-lib",
                ),
            status = ProposalStatus.PENDING,
            targetKey = TARGET,
            proposedBy = "copilot",
            proposedByKind = "agent",
            confidence = 0.9,
            rationale = "declared in build.gradle.kts line 42",
            evidence = listOf("build.gradle.kts:42"),
            createdAt = Instant.parse("2026-12-01T10:00:00Z"),
            warnings = listOf("toId not found"),
        )

    @Test
    fun `a proposal is 201 pending, with its provenance as an agent's inference and the warnings found`() {
        whenever(useCase.propose(any())).thenReturn(pending)

        mockMvc
            .perform(
                post("/api/v1/proposals")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"kind": "edge",
                         "payload": {"type": "DEPENDS_ON", "fromId": "Repository:github.com/acme/payments",
                                     "toId": "Repository:github.com/acme/shared-lib", "props": {"kind": "library"}},
                         "confidence": 0.9, "rationale": "declared in build.gradle.kts line 42",
                         "evidence": ["build.gradle.kts:42"]}
                        """.trimIndent(),
                    ),
            ).andExpect(status().isCreated)
            .andExpect(jsonPath("$.id").value(ID))
            .andExpect(jsonPath("$.status").value("pending"))
            .andExpect(jsonPath("$.kind").value("edge"))
            .andExpect(jsonPath("$.payload.type").value("DEPENDS_ON"))
            .andExpect(jsonPath("$.payload.op").value("create"))
            .andExpect(jsonPath("$.targetKey").value(TARGET))
            .andExpect(jsonPath("$.proposedBy").value("copilot"))
            .andExpect(jsonPath("$.proposedByKind").value("agent"))
            .andExpect(jsonPath("$.provenance.sourceSystem").value("agent:copilot"))
            .andExpect(jsonPath("$.provenance.sourceId").value(ID))
            .andExpect(jsonPath("$.provenance.inferred").value(true))
            .andExpect(jsonPath("$.provenance.confidence").value(0.9))
            .andExpect(jsonPath("$.validation.warnings[0]").value("toId not found"))
            .andExpect(jsonPath("$.decidedAt").doesNotExist())

        val submitted = argumentCaptor<ProposalSubmission>()
        verify(useCase).propose(submitted.capture())
        assertEquals("edge", submitted.firstValue.kind)
        assertEquals("DEPENDS_ON", submitted.firstValue.type)
        assertEquals("Repository:github.com/acme/shared-lib", submitted.firstValue.toId)
        assertEquals(mapOf("kind" to "library"), submitted.firstValue.props)
        assertEquals(0.9, submitted.firstValue.confidence)
        assertEquals(listOf("build.gradle.kts:42"), submitted.firstValue.evidence)
        assertEquals(false, submitted.firstValue.force)
    }

    @Test
    fun `force is read from the query, so new evidence may override a rejection`() {
        whenever(useCase.propose(any())).thenReturn(pending.copy(supersedes = "old"))

        mockMvc
            .perform(
                post("/api/v1/proposals")
                    .param("force", "true")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"kind": "node", "payload": {"type": "Team", "props": {"name": "payments"}}, "confidence": 0.5}"""),
            ).andExpect(status().isCreated)
            .andExpect(jsonPath("$.supersedes").value("old"))

        val submitted = argumentCaptor<ProposalSubmission>()
        verify(useCase).propose(submitted.capture())
        assertEquals(true, submitted.firstValue.force)
        assertEquals("node", submitted.firstValue.kind)
    }

    @Test
    fun `an auto-accepted proposal is still answered 201, accepted by auto`() {
        whenever(useCase.propose(any())).thenReturn(
            pending.copy(status = ProposalStatus.ACCEPTED, decidedBy = "auto", decidedAt = Instant.parse("2026-12-01T10:00:00Z")),
        )

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.status").value("accepted"))
            .andExpect(jsonPath("$.decidedBy").value("auto"))
    }

    @Test
    fun `an edge the ontology does not allow is the direct write's 400, with the allowed pairs`() {
        whenever(useCase.propose(any())).thenThrow(
            EdgeNotAllowedException("OWNED_BY", "Repository", "Repository", listOf("Repository" to "Team")),
        )

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("edge not allowed"))
            .andExpect(jsonPath("$.allowed[0].from").value("Repository"))
            .andExpect(jsonPath("$.allowed[0].to").value("Team"))
    }

    @Test
    fun `a confidence of certainty is 400 naming the field`() {
        whenever(useCase.propose(any())).thenThrow(
            ProposalValidationException(listOf(PropertyError("confidence", "must be between 0.0 and 0.99"))),
        )

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errors[0].field").value("confidence"))
            .andExpect(jsonPath("$.errors[0].message").value("must be between 0.0 and 0.99"))
    }

    @Test
    fun `an unknown node type is the node API's 404`() {
        whenever(useCase.propose(any())).thenThrow(NodeTypeNotFoundException("Spaceship"))

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("unknown node type"))
    }

    @Test
    fun `a pending proposal of the same fact is 409 naming it`() {
        whenever(useCase.propose(any())).thenThrow(ProposalExistsException("first"))

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("proposal exists"))
            .andExpect(jsonPath("$.existingId").value("first"))
    }

    @Test
    fun `a fact the graph already holds unchanged is 409 naming it`() {
        whenever(useCase.propose(any())).thenThrow(FactAlreadyAssertedException(TARGET))

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("already asserted"))
            .andExpect(jsonPath("$.id").value(TARGET))
    }

    @Test
    fun `a proposal a curator rejected is 409 with the rejection's reason`() {
        whenever(useCase.propose(any())).thenThrow(PreviouslyRejectedException("old", "vendored"))

        mockMvc
            .perform(post("/api/v1/proposals").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("previously rejected"))
            .andExpect(jsonPath("$.proposalId").value("old"))
            .andExpect(jsonPath("$.reason").value("vendored"))
    }

    @Test
    fun `the queue is a page of proposals with the cursor to the next, filtered as asked`() {
        whenever(useCase.list(any())).thenReturn(ProposalPage(listOf(pending), "next-page"))

        mockMvc
            .perform(
                get("/api/v1/proposals")
                    .param("status", "pending")
                    .param("type", "DEPENDS_ON")
                    .param("proposedBy", "agent:copilot")
                    .param("cursor", "c1")
                    .param("limit", "10"),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(ID))
            .andExpect(jsonPath("$.items[0].rationale").value("declared in build.gradle.kts line 42"))
            .andExpect(jsonPath("$.items[0].evidence[0]").value("build.gradle.kts:42"))
            .andExpect(jsonPath("$.nextCursor").value("next-page"))

        val query = argumentCaptor<ProposalListQuery>()
        verify(useCase).list(query.capture())
        assertEquals(ProposalListQuery("pending", "DEPENDS_ON", "agent:copilot", "c1", 10), query.firstValue)
    }

    @Test
    fun `one proposal is answered whole, and an unknown one is 404`() {
        whenever(useCase.get(ID)).thenReturn(pending)
        whenever(useCase.get("nope")).thenThrow(ProposalNotFoundException("nope"))

        mockMvc
            .perform(get("/api/v1/proposals/$ID"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.payload.props.manifest").value("build.gradle.kts"))
            .andExpect(jsonPath("$.payload.fromId").value("Repository:github.com/acme/payments"))
        mockMvc
            .perform(get("/api/v1/proposals/nope"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("proposal not found"))
            .andExpect(jsonPath("$.id").value("nope"))
    }

    @Test
    fun `accepting answers 200 accepted, naming what was written`() {
        val accepted =
            pending.copy(
                status = ProposalStatus.ACCEPTED,
                decidedBy = "alice",
                decidedAt = Instant.parse("2026-12-02T10:00:00Z"),
            )
        whenever(useCase.accept(ID)).thenReturn(
            ProposalDecision(
                accepted,
                AppliedFact(
                    TARGET,
                    ChangedEdge("DEPENDS_ON", "Repository:github.com/acme/payments", "Repository:github.com/acme/shared-lib"),
                ),
            ),
        )

        mockMvc
            .perform(post("/api/v1/proposals/$ID/accept"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(ID))
            .andExpect(jsonPath("$.status").value("accepted"))
            .andExpect(jsonPath("$.decidedBy").value("alice"))
            .andExpect(jsonPath("$.decidedAt").value("2026-12-02T10:00:00Z"))
            .andExpect(jsonPath("$.created.edge.type").value("DEPENDS_ON"))
            .andExpect(jsonPath("$.created.edge.toId").value("Repository:github.com/acme/shared-lib"))
    }

    @Test
    fun `accepting a node proposal names the node written`() {
        whenever(useCase.accept(ID)).thenReturn(
            ProposalDecision(pending.copy(status = ProposalStatus.ACCEPTED), AppliedFact("Team:payments", null)),
        )

        mockMvc
            .perform(post("/api/v1/proposals/$ID/accept"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.created.id").value("Team:payments"))
            .andExpect(jsonPath("$.created.edge").doesNotExist())
    }

    @Test
    fun `a proposal that no longer applies stays pending, 409 with what failed`() {
        whenever(useCase.accept(ID)).thenThrow(
            ProposalCannotApplyException(listOf(PropertyError("toId", "Repository:github.com/acme/shared-lib not found"))),
        )

        mockMvc
            .perform(post("/api/v1/proposals/$ID/accept"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("cannot apply"))
            .andExpect(jsonPath("$.errors[0].field").value("toId"))
    }

    @Test
    fun `deciding a decided proposal is 409 naming its status`() {
        whenever(useCase.accept(ID)).thenThrow(ProposalDecidedException(ID, ProposalStatus.REJECTED))

        mockMvc
            .perform(post("/api/v1/proposals/$ID/accept"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("proposal decided"))
            .andExpect(jsonPath("$.status").value("rejected"))
    }

    @Test
    fun `rejecting records the reason`() {
        whenever(useCase.reject(ID, "vendored")).thenReturn(
            pending.copy(status = ProposalStatus.REJECTED, decidedBy = "alice", reason = "vendored"),
        )

        mockMvc
            .perform(post("/api/v1/proposals/$ID/reject").contentType(MediaType.APPLICATION_JSON).content("""{"reason": "vendored"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("rejected"))
            .andExpect(jsonPath("$.reason").value("vendored"))
    }

    @Test
    fun `a rejection with no reason is 400 naming the field`() {
        whenever(
            useCase.reject(ID, null),
        ).thenThrow(ProposalValidationException(listOf(PropertyError("reason", "a rejection needs a reason"))))

        mockMvc
            .perform(post("/api/v1/proposals/$ID/reject").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errors[0].field").value("reason"))
    }

    private companion object {
        const val ID = "6f1c3a52-6c55-4cf4-9b8b-2b3a1c9e8d10"
        const val TARGET = "DEPENDS_ON:Repository:github.com/acme/payments>Repository:github.com/acme/shared-lib"
        const val BODY = """{"kind": "edge", "payload": {"type": "OWNED_BY"}, "confidence": 0.9}"""
    }
}
