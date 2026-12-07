package com.repodatagraph.adapter.`in`.rest

import com.fasterxml.jackson.databind.ObjectMapper
import com.repodatagraph.adapter.`in`.agent.AgentRateLimiter
import com.repodatagraph.adapter.`in`.security.PolicyRefusalAdvice
import com.repodatagraph.domain.exception.InvalidQueryParameterException
import com.repodatagraph.domain.exception.NodeNotFoundException
import com.repodatagraph.domain.exception.PolicyDeniedException
import com.repodatagraph.domain.model.BudgetUsed
import com.repodatagraph.domain.model.Direction
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.PackBudget
import com.repodatagraph.domain.model.PackCitation
import com.repodatagraph.domain.model.PackExclusions
import com.repodatagraph.domain.model.PackFormat
import com.repodatagraph.domain.model.PackInclude
import com.repodatagraph.domain.model.PackManifest
import com.repodatagraph.domain.model.PackRequest
import com.repodatagraph.domain.model.PackSelection
import com.repodatagraph.domain.model.PropertyMode
import com.repodatagraph.domain.model.RenderedPack
import com.repodatagraph.domain.policy.Subject
import com.repodatagraph.domain.policy.SubjectKind
import com.repodatagraph.domain.port.`in`.ContextPackUseCase
import com.repodatagraph.domain.port.out.CurrentSubject
import com.repodatagraph.observability.ContextPackMetrics
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * The HTTP contract of `POST /api/v1/context-pack` (#96, #79): a body naming a template and its start,
 * or anchors, a budget in nodes, tokens or bytes and a format, each field refused by name when it is
 * missing or out of bounds (`400 {error, field}`); an unknown anchor a 404 naming it; and the pack
 * answered in the format asked for, with its manifest in `X-Sdlc-Context-Manifest`. What a pack holds
 * is the use case's business, and is mocked here; how each format writes it is the renderers'.
 */
@WebMvcTest(ContextPackController::class)
@Import(PolicyRefusalAdvice::class)
class ContextPackControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @MockitoBean
    private lateinit var useCase: ContextPackUseCase

    @MockitoBean
    private lateinit var subjects: CurrentSubject

    @MockitoBean
    private lateinit var limiter: AgentRateLimiter

    @MockitoBean
    private lateinit var metrics: ContextPackMetrics

    private val payments = "Repository:github.com/acme/payments"

    private val manifest =
        PackManifest(
            candidates = 4,
            includedNodes = 2,
            includedEdges = 1,
            includedStubs = 0,
            excluded = PackExclusions(1, 0, emptyList(), 0, truncatedCandidates = false),
            requested = PackBudget(maxTokens = 200),
            used = BudgetUsed(nodes = 2, tokens = 42, bytes = 160),
            estimator = "heuristic",
            asOf = null,
            policyRevision = "sdlc-authz-1.2.0",
            citations = linkedMapOf("n1" to PackCitation(payments)),
            freshness = mapOf("github" to 90L),
            generatedAt = Instant.parse("2026-12-07T10:00:00Z"),
            packHash = "a".repeat(64),
        )

    private fun rendered(format: PackFormat) =
        RenderedPack(
            body =
                when (format) {
                    PackFormat.MARKDOWN -> "# Context pack (1 anchor, depth 2, asOf current, 42/200 tokens)\n## [n1] Repository x\n"
                    PackFormat.JSONLD -> """{"@context":{},"@graph":[]}"""
                    PackFormat.JSON -> """{"nodes":[],"edges":[]}"""
                },
            format = format,
            manifest = manifest,
        )

    private fun contextPack(body: String): ResultActions =
        mockMvc.perform(post("/api/v1/context-pack").contentType(MediaType.APPLICATION_JSON).content(body))

    private fun requests(count: Int = 1): List<PackRequest> {
        val captor = argumentCaptor<PackRequest>()
        verify(useCase, times(count)).render(captor.capture())
        return captor.allValues
    }

    private fun agent() {
        whenever(subjects.current()).thenReturn(Subject("copilot", SubjectKind.AGENT))
    }

    @Test
    fun `a template body as #96 takes it becomes a template pack with a budget of nodes, answered as JSON`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.JSON))

        contextPack("""{"startId":"$payments","template":"change-impact","budget":20}""")
            .andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(content().string("""{"nodes":[],"edges":[]}"""))

        assertEquals(
            PackRequest(
                selection = PackSelection.Template(NodeKey.parse(payments), "change-impact"),
                budget = PackBudget(maxNodes = 20, nodesOnly = true),
                minConfidence = 0.0,
                format = PackFormat.JSON,
            ),
            requests().single(),
        )
    }

    @Test
    fun `an anchors body is read with its defaults - depth 2, both ways, confidence 0_5, summary properties`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.MARKDOWN))

        contextPack("""{"anchors":["$payments","github.com/acme/web"],"budget":{"maxTokens":2000},"format":"markdown"}""")
            .andExpect(status().isOk)

        assertEquals(
            PackRequest(
                selection = PackSelection.Anchors(listOf(payments, "github.com/acme/web")),
                budget = PackBudget(maxTokens = 2000),
                minConfidence = 0.5,
                include = PackInclude(),
                format = PackFormat.MARKDOWN,
            ),
            requests().single(),
        )
    }

    @Test
    fun `every field of an anchors body reaches the use case`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.JSONLD))

        contextPack(
            """
            {"anchors":["$payments"],"depth":3,"direction":"out","edgeTypes":["OWNED_BY"],"nodeTypes":["Team"],
             "minConfidence":0.7,"budget":{"maxTokens":500,"maxBytes":4096,"maxNodes":12},"format":"jsonld",
             "include":{"provenance":false,"properties":"all","retired":true,"stubs":true},
             "asOf":"2026-09-11T00:00:00Z","includeImpact":true}
            """.trimIndent(),
        ).andExpect(status().isOk)

        assertEquals(
            PackRequest(
                selection =
                    PackSelection.Anchors(
                        listOf(payments),
                        3,
                        Direction.OUTGOING,
                        setOf("OWNED_BY"),
                        setOf("Team"),
                        includeImpact = true,
                    ),
                budget = PackBudget(maxNodes = 12, maxTokens = 500, maxBytes = 4096),
                minConfidence = 0.7,
                include = PackInclude(provenance = false, properties = PropertyMode.ALL, retired = true, stubs = true),
                format = PackFormat.JSONLD,
                asOf = Instant.parse("2026-09-11T00:00:00Z"),
            ),
            requests().single(),
        )
    }

    @Test
    fun `Markdown is answered as text-markdown, with the manifest and its moment and hash in a base64 header`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.MARKDOWN))

        val response =
            contextPack("""{"anchors":["$payments"],"budget":{"maxTokens":200},"format":"markdown"}""")
                .andExpect(status().isOk)
                .andExpect(content().contentTypeCompatibleWith(MediaType("text", "markdown")))
                .andExpect(header().string("Content-Type", containsString("charset=UTF-8")))
                .andExpect(content().string(rendered(PackFormat.MARKDOWN).body))
                .andReturn()
                .response

        val decoded = objectMapper.readTree(Base64.getDecoder().decode(response.getHeader("X-Sdlc-Context-Manifest")))
        assertEquals(2, decoded.path("included").path("nodes").asInt())
        assertEquals(1, decoded.path("excluded").path("belowConfidence").asInt())
        assertEquals(
            200,
            decoded
                .path("budget")
                .path("requested")
                .path("maxTokens")
                .asInt(),
        )
        assertEquals(
            42,
            decoded
                .path("budget")
                .path("used")
                .path("tokens")
                .asInt(),
        )
        assertEquals("heuristic", decoded.path("budget").path("estimator").asText())
        assertEquals("sdlc-authz-1.2.0", decoded.path("policyRevision").asText())
        assertEquals(
            payments,
            decoded
                .path("citations")
                .path("n1")
                .path("id")
                .asText(),
        )
        assertEquals(90, decoded.path("freshness").path("github").asInt())
        assertEquals("2026-12-07T10:00:00Z", decoded.path("generatedAt").asText())
        assertEquals("a".repeat(64), decoded.path("packHash").asText())
    }

    private fun headerOf(body: String): com.fasterxml.jackson.databind.JsonNode {
        val response = contextPack(body).andExpect(status().isOk).andReturn().response
        return objectMapper.readTree(Base64.getDecoder().decode(response.getHeader("X-Sdlc-Context-Manifest")))
    }

    @Test
    fun `a JSON or JSON-LD pack's header leaves the citations to the body`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.JSON))

        val decoded = headerOf("""{"anchors":["$payments"],"budget":{"maxTokens":200}}""")

        assertTrue(decoded.path("citations").isMissingNode)
        assertEquals("a".repeat(64), decoded.path("packHash").asText())
    }

    @Test
    fun `a Markdown pack's citations too large for a header are left out, and it says so`() {
        val many = (1..2000).associate { "n$it" to PackCitation("Repository:github.com/acme/repository-number-$it") }
        whenever(
            useCase.render(any()),
        ).thenReturn(rendered(PackFormat.MARKDOWN).let { it.copy(manifest = it.manifest.copy(citations = many)) })

        val decoded = headerOf("""{"anchors":["$payments"],"budget":{"maxTokens":200},"format":"markdown"}""")

        assertTrue(decoded.path("citations").isMissingNode)
        assertTrue(decoded.path("citationsOmitted").asBoolean())
    }

    @Test
    fun `JSON-LD is answered as application-ld+json`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.JSONLD))

        contextPack("""{"anchors":["$payments"],"budget":{"maxTokens":200},"format":"jsonld"}""")
            .andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith(MediaType("application", "ld+json")))
            .andExpect(header().exists("X-Sdlc-Context-Manifest"))
    }

    @Test
    fun `a pack is counted`() {
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.MARKDOWN))

        contextPack("""{"anchors":["$payments"],"budget":{"maxTokens":200},"format":"markdown"}""").andExpect(status().isOk)

        verify(metrics).record(rendered(PackFormat.MARKDOWN))
    }

    @ParameterizedTest(name = "{1} is refused naming {0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "startId | {\"template\":\"change-impact\",\"budget\":10}",
            "startId | {\"startId\":\"settlement-api\",\"template\":\"change-impact\",\"budget\":10}",
            "template | {\"startId\":\"Repository:github.com/acme/settlement-api\",\"budget\":10}",
            "template | {\"startId\":\"Repository:github.com/acme/settlement-api\",\"template\":\" \",\"budget\":10}",
            "budget | {\"startId\":\"Repository:github.com/acme/settlement-api\",\"template\":\"change-impact\"}",
            "budget | {\"startId\":\"Repository:github.com/acme/settlement-api\",\"template\":\"change-impact\",\"budget\":0}",
            "budget | {\"startId\":\"Repository:github.com/acme/settlement-api\",\"template\":\"change-impact\",\"budget\":501}",
            "asOf | {\"startId\":\"Team:platform\",\"template\":\"change-impact\",\"budget\":5,\"asOf\":\"2026-09-10\"}",
            "anchors | {\"anchors\":[],\"budget\":{\"maxTokens\":100}}",
            "anchors | {\"anchors\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\",\"g\",\"h\",\"i\",\"j\",\"k\"],\"budget\":{\"maxTokens\":100}}",
            "anchors | {\"anchors\":[\"Team:x\"],\"startId\":\"Team:x\",\"template\":\"change-impact\",\"budget\":{\"maxTokens\":100}}",
            "depth | {\"anchors\":[\"Team:x\"],\"depth\":4,\"budget\":{\"maxTokens\":100}}",
            "direction | {\"anchors\":[\"Team:x\"],\"direction\":\"sideways\",\"budget\":{\"maxTokens\":100}}",
            "minConfidence | {\"anchors\":[\"Team:x\"],\"minConfidence\":1.5,\"budget\":{\"maxTokens\":100}}",
            "budget | {\"anchors\":[\"Team:x\"]}",
            "budget | {\"anchors\":[\"Team:x\"],\"budget\":{}}",
            "budget.maxTokens | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxTokens\":0}}",
            "budget.maxBytes | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxBytes\":-1}}",
            "budget.maxNodes | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxNodes\":501}}",
            "budget.maxTokens | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxTokens\":1.5}}",
            "budget.words | {\"anchors\":[\"Team:x\"],\"budget\":{\"words\":10}}",
            "format | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxTokens\":100},\"format\":\"yaml\"}",
            "include.properties | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxTokens\":100},\"include\":{\"properties\":\"some\"}}",
            "include.stubs | {\"anchors\":[\"Team:x\"],\"budget\":{\"maxTokens\":100},\"include\":{\"stubs\":\"yes\"}}",
        ],
    )
    fun `a missing or malformed field is 400 naming it, and nothing is read`(
        field: String,
        body: String,
    ) {
        contextPack(body)
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value(field))

        verify(useCase, never()).render(any())
    }

    @Test
    fun `a budget out of bounds names the bound`() {
        contextPack("""{"startId":"$payments","template":"change-impact","budget":501}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value(containsString("1 and 500")))
    }

    @Test
    fun `a budget above the hard cap is 400 naming the field, as the use case refuses it`() {
        whenever(useCase.render(any())).thenThrow(InvalidQueryParameterException("budget.maxTokens", "maxTokens must be at most 8000"))

        contextPack("""{"anchors":["$payments"],"budget":{"maxTokens":50000}}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("budget.maxTokens"))
            .andExpect(jsonPath("$.error").value(containsString("8000")))
    }

    @Test
    fun `an unknown anchor is 404 naming every one that is missing`() {
        whenever(useCase.render(any())).thenThrow(
            NodeNotFoundException(listOf(NodeKey.parse("Repository:github.com/acme/a"), NodeKey.parse("Repository:github.com/acme/b"))),
        )

        contextPack("""{"anchors":["Repository:github.com/acme/a","Repository:github.com/acme/b"],"budget":{"maxTokens":100}}""")
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.missing[0]").value("Repository:github.com/acme/a"))
            .andExpect(jsonPath("$.missing[1]").value("Repository:github.com/acme/b"))
    }

    @Test
    fun `an anchor the caller may not see is refused as the policy refuses a read of it`() {
        whenever(
            useCase.render(any()),
        ).thenThrow(PolicyDeniedException("sensitivity", "ServicePrincipal is above what the subject is cleared for"))

        contextPack("""{"anchors":["ServicePrincipal:copilot"],"budget":{"maxTokens":100}}""")
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error").value("policy denied"))
            .andExpect(jsonPath("$.policy").value("sensitivity"))
    }

    @Test
    fun `an agent past its rate is refused 429 with when to retry, and nothing is read`() {
        agent()
        whenever(limiter.acquire("context-pack:agent:copilot")).thenReturn(Duration.ofSeconds(7))

        contextPack("""{"anchors":["$payments"],"budget":{"maxTokens":200}}""")
            .andExpect(status().isTooManyRequests)
            .andExpect(header().string("Retry-After", "7"))
            .andExpect(jsonPath("$.error").value("rate_limited"))
            .andExpect(jsonPath("$.retryAfterSeconds").value(7))

        verify(useCase, never()).render(any())
    }

    @Test
    fun `a person is not rate limited here, as on the rest of the REST API`() {
        whenever(subjects.current()).thenReturn(Subject("alice", SubjectKind.USER))
        whenever(useCase.render(any())).thenReturn(rendered(PackFormat.JSON))

        contextPack("""{"anchors":["$payments"],"budget":{"maxTokens":200}}""").andExpect(status().isOk)

        verify(limiter, never()).acquire(any())
    }
}
