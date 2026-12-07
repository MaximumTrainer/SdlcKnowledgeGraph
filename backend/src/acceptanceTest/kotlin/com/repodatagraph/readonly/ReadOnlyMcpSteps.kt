package com.repodatagraph.readonly

import com.repodatagraph.acceptance.support.McpWorld
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * MCP and the persisted queries on the read-only instance (#31, #97), as the anonymous reader the
 * dogfood serves: every request carries no token at all.
 */
class ReadOnlyMcpSteps(
    private val mcp: McpWorld,
) {
    @When("an anonymous MCP client lists the tools")
    fun anAnonymousClientListsTheTools() {
        mcp.listTools(McpWorld.ANONYMOUS)
    }

    @Then("the anonymous tool list includes {string}")
    fun theAnonymousToolListIncludes(names: String) {
        val missing = names.split(",").map(String::trim) - mcp.names().toSet()
        assertTrue(missing.isEmpty(), "missing $missing from ${mcp.names()}")
    }

    @When("an anonymous MCP client calls {string} with {string}")
    fun anAnonymousClientCalls(
        tool: String,
        arguments: String,
    ) {
        mcp.call(tool, arguments, McpWorld.ANONYMOUS)
    }

    @Then("the anonymous tool call succeeds")
    fun theCallSucceeds() {
        assertNotEquals(true, mcp.lastResult().isError(), mcp.lastText())
    }

    @Then("the anonymous tool result mentions {string}")
    fun theResultMentions(text: String) {
        assertTrue(text in mcp.lastText(), mcp.lastText())
    }

    @Then("the anonymous tool call fails with an error starting {string}")
    fun theCallFails(prefix: String) {
        assertEquals(true, mcp.lastResult().isError(), mcp.lastText())
        assertTrue(mcp.lastText().startsWith(prefix), mcp.lastText())
    }

    @Then("the anonymous tool error contains {string}")
    fun theErrorContains(text: String) {
        assertTrue(text in mcp.lastText(), mcp.lastText())
    }
}
