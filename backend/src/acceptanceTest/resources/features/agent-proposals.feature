Feature: Agent proposals
  An agent that finds a fact its sources missed - a dependency in a build file, the owner of an
  untagged queue - has somewhere to put it (#74, ADR-0025). It proposes any node or edge the
  ontology permits, validated exactly as a direct write would be, and the proposal waits in one
  review queue until a curator accepts it, when the fact is written as the curator's own word, or
  rejects it, when the rejection is kept so the same proposal is not made again. Agents never write
  to the graph directly.

  Background:
    Given an API key "copilot" with kind "agent" and role "agent-curator"
    And a user "alice" with role "curator"
    And Repository "github.com/acme/payments" and Repository "github.com/acme/shared-lib" exist

  Scenario: An agent proposes a dependency it found in a build file
    When copilot proposes the DEPENDS_ON edge from "github.com/acme/payments" to "github.com/acme/shared-lib" with confidence 0.9 and rationale "declared in build.gradle.kts line 42"
    Then the response status is 201 and status is "pending"
    And no DEPENDS_ON edge exists between the two repositories yet
    And the proposal's provenance sourceSystem is "agent:copilot" and inferred is true

  Scenario: A proposal is validated like a direct write
    When copilot proposes an edge with payload type "OWNED_BY" from "Repository:github.com/acme/payments" to "Repository:github.com/acme/shared-lib"
    Then the response status is 400 with error "edge not allowed" and an allowed list

  Scenario: An agent cannot claim certainty
    When copilot proposes the DEPENDS_ON edge from "github.com/acme/payments" to "github.com/acme/shared-lib" with confidence 1.0 and rationale "certain"
    Then the response status is 400 and the error names the field "confidence"

  Scenario: A curator accepts the proposal and the fact carries manual provenance
    Given the DEPENDS_ON proposal is pending
    When alice accepts the proposal
    Then the response status is 200 and status is "accepted"
    And a DEPENDS_ON edge exists with provenance sourceSystem "manual" and confidence 1.0
    And an AuditEvent "proposal.accepted" with details.proposedBy "agent:copilot" exists
    And the change feed holds a "proposal.accepted" event for the proposal

  Scenario: An agent cannot accept proposals
    Given the DEPENDS_ON proposal is pending
    When copilot accepts the proposal
    Then the response status is 403

  Scenario: A rejected proposal is not re-proposed
    Given the DEPENDS_ON proposal is pending
    When alice rejects the proposal with reason "shared-lib is vendored, not depended on"
    And copilot proposes the same proposal again
    Then the response status is 409 with error "previously rejected" and the reason "shared-lib is vendored, not depended on"
    And the change feed holds a "proposal.rejected" event for the proposal

  Scenario: New evidence may override a rejection
    Given the DEPENDS_ON proposal was rejected
    When copilot proposes the same proposal with force and evidence "settings.gradle.kts includeBuild"
    Then the response status is 201 and status is "pending"
    And the new proposal SUPERSEDES the rejected one

  Scenario: Direct writes by agents stay refused
    When copilot POSTs the same DEPENDS_ON edge to the edges API
    Then the response status is 403

  Scenario: A second proposal of a pending fact names the first
    Given the DEPENDS_ON proposal is pending
    When copilot proposes the same proposal again
    Then the response status is 409 with error "proposal exists" naming the pending proposal

  Scenario: The review queue lists pending proposals by type and proposer
    Given the DEPENDS_ON proposal is pending
    When alice lists the proposals with status "pending" and type "DEPENDS_ON" proposed by "agent:copilot"
    Then the list holds the DEPENDS_ON proposal with its rationale
    When alice lists the proposals with status "pending" and type "OWNED_BY" proposed by "agent:copilot"
    Then the list is empty

  Scenario: An agent proposes a fact through MCP
    When the agent "copilot" lists the tools over MCP with its role
    Then the tools include "propose_fact"
    When the agent "copilot" calls "propose_fact" with the DEPENDS_ON edge
    Then the tool succeeds
    And the tool result field "result.status" is "pending"
    When the agent "copilot" calls "propose_fact" with the DEPENDS_ON edge
    Then the tool fails with an error starting "duplicate"
    And the tool error contains "proposal exists"

  Scenario: The propose tool is not listed to a key without agent-curator
    Given an API key "reader-bot" with kind "agent" and role "agent-reader"
    When the agent "reader-bot" lists the tools over MCP with its role
    Then the tools do not include "propose_fact"
