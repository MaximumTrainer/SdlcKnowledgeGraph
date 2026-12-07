package com.repodatagraph.application.proposals

import com.repodatagraph.adapter.out.ontology.YamlOntologyLoader
import com.repodatagraph.application.PropertyValidator
import com.repodatagraph.domain.exception.EdgeNotAllowedException
import com.repodatagraph.domain.exception.EdgeValidationException
import com.repodatagraph.domain.exception.NodeTypeNotFoundException
import com.repodatagraph.domain.exception.NodeValidationException
import com.repodatagraph.domain.exception.ProposalValidationException
import com.repodatagraph.domain.exception.SelfEdgeException
import com.repodatagraph.domain.exception.UnknownEdgeTypeException
import com.repodatagraph.domain.identity.DerivedProperties
import com.repodatagraph.domain.identity.GitRemoteParser
import com.repodatagraph.domain.model.NodeKey
import com.repodatagraph.domain.model.ProposalKind
import com.repodatagraph.domain.model.ProposalSubmission
import com.repodatagraph.domain.ontology.IdentityResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.core.io.DefaultResourceLoader

/**
 * A proposal is refused for exactly the reasons a direct write would be (#74, FR2): the same
 * property validation, the same endpoint rules, the same exceptions and so the same 400 and 404
 * bodies. Beyond that, a proposal may not claim certainty, and names what it is about.
 */
class ProposalValidatorTest {
    private val registry = YamlOntologyLoader(DefaultResourceLoader()).load()
    private val validator = ProposalValidator(registry, IdentityResolver(), DerivedProperties(GitRemoteParser()), PropertyValidator())

    private val dependsOn =
        ProposalSubmission(
            kind = "edge",
            type = "DEPENDS_ON",
            props = mapOf("kind" to "library", "manifest" to "build.gradle.kts"),
            fromId = "Repository:github.com/acme/payments",
            toId = "Repository:github.com/acme/shared-lib",
            confidence = 0.9,
            rationale = "declared in build.gradle.kts line 42",
            evidence = listOf("build.gradle.kts:42"),
        )

    private fun fieldsOf(failure: ProposalValidationException) = failure.errors.map { it.field }

    @Test
    fun `an edge the ontology allows is valid, keyed by its triple`() {
        val valid = validator.validate(dependsOn)

        assertEquals(ProposalKind.EDGE, valid.kind)
        assertEquals("DEPENDS_ON:Repository:github.com/acme/payments>Repository:github.com/acme/shared-lib", valid.targetKey)
        assertEquals(NodeKey("Repository", "github.com/acme/payments"), valid.from)
        assertEquals(NodeKey("Repository", "github.com/acme/shared-lib"), valid.to)
        assertEquals("DEPENDS_ON", valid.payload.type)
        assertEquals("Repository:github.com/acme/shared-lib", valid.payload.toId)
    }

    @Test
    fun `a proposal cannot claim certainty, nor less than nothing, nor leave it out`() {
        listOf(1.0, 0.995, -0.1, null).forEach { confidence ->
            val failure = assertThrows<ProposalValidationException> { validator.validate(dependsOn.copy(confidence = confidence)) }
            assertEquals(listOf("confidence"), fieldsOf(failure), "confidence $confidence")
        }
        validator.validate(dependsOn.copy(confidence = 0.99))
        validator.validate(dependsOn.copy(confidence = 0.0))
    }

    @Test
    fun `a kind other than node or edge is refused naming the field`() {
        val failure = assertThrows<ProposalValidationException> { validator.validate(dependsOn.copy(kind = "fact")) }

        assertEquals(listOf("kind"), fieldsOf(failure))
    }

    @Test
    fun `an edge between types the ontology does not join is the edge API's refusal, with the allowed pairs`() {
        val failure =
            assertThrows<EdgeNotAllowedException> {
                validator.validate(dependsOn.copy(type = "OWNED_BY", props = emptyMap()))
            }

        assertEquals("OWNED_BY", failure.type)
        assertEquals(true, failure.allowed.contains("Repository" to "Team"))
    }

    @Test
    fun `an edge's properties are validated as the edge API validates them`() {
        assertThrows<EdgeValidationException> { validator.validate(dependsOn.copy(props = mapOf("manifest" to "x"))) }
        assertThrows<EdgeValidationException> { validator.validate(dependsOn.copy(props = mapOf("kind" to "telepathy"))) }
    }

    @Test
    fun `an undeclared edge type, an edge to itself, or one without both ends is refused`() {
        assertThrows<UnknownEdgeTypeException> { validator.validate(dependsOn.copy(type = "LOVES")) }
        assertThrows<SelfEdgeException> { validator.validate(dependsOn.copy(toId = dependsOn.fromId)) }
        val failure = assertThrows<ProposalValidationException> { validator.validate(dependsOn.copy(fromId = null)) }
        assertEquals(listOf("payload.fromId"), fieldsOf(failure))
    }

    @Test
    fun `a node is keyed by the identity its properties derive, as the node API derives it`() {
        val valid =
            validator.validate(
                ProposalSubmission(
                    kind = "node",
                    type = "Repository",
                    props =
                        mapOf(
                            "url" to "https://github.com/acme/ledger",
                            "defaultBranch" to "main",
                            "topics" to emptyList<String>(),
                            "codeowners" to emptyList<String>(),
                        ),
                    confidence = 0.6,
                ),
            )

        assertEquals("Repository:github.com/acme/ledger", valid.targetKey)
        assertEquals(NodeKey("Repository", "github.com/acme/ledger"), valid.node)
        assertEquals("ledger", valid.payload.props["name"], "the derived properties travel with the proposal")
    }

    @Test
    fun `a node the registry would refuse is refused with the node API's errors`() {
        assertThrows<NodeValidationException> {
            validator.validate(
                ProposalSubmission(
                    kind = "node",
                    type = "Repository",
                    props =
                        mapOf(
                            "url" to "https://github.com/acme/ledger",
                        ),
                    confidence = 0.6,
                ),
            )
        }
    }

    @Test
    fun `an undeclared node type is the node API's 404`() {
        assertThrows<NodeTypeNotFoundException> {
            validator.validate(ProposalSubmission(kind = "node", type = "Spaceship", props = emptyMap(), confidence = 0.6))
        }
    }

    @Test
    fun `the graph's own records are not proposed`() {
        listOf("SyncRun", "ChangeEvent", "ServicePrincipal").forEach { type ->
            val failure =
                assertThrows<ProposalValidationException> {
                    validator.validate(ProposalSubmission(kind = "node", type = type, props = mapOf("id" to "x"), confidence = 0.6))
                }
            assertEquals(listOf("payload.type"), fieldsOf(failure), type)
        }
    }

    @Test
    fun `evidence is bounded, so a proposal cannot carry a file`() {
        val many = (1..ProposalValidator.MAX_EVIDENCE + 1).map { "file-$it" }
        val long = listOf("x".repeat(ProposalValidator.MAX_EVIDENCE_LENGTH + 1))

        assertEquals(listOf("evidence"), fieldsOf(assertThrows { validator.validate(dependsOn.copy(evidence = many)) }))
        assertEquals(listOf("evidence"), fieldsOf(assertThrows { validator.validate(dependsOn.copy(evidence = long)) }))
    }
}
