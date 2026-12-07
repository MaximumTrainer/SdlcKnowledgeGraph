Feature: Agents use the graph through MCP
  The API serves the Model Context Protocol over streamable HTTP at /mcp (#97, #31), so any
  MCP-capable agent can use the graph with no bespoke integration. The tool list is generated from
  the ontology registry, so it stays correct as the registry grows: the read tools take the
  registry's types, edges and templates as their enums, and each node type a person may write has
  an upsert tool whose schema is the registry's properties.

  A tool call is the REST request it stands for, made with the caller's own credentials, so it is
  decided by the same authorisation policy, filtered by the same redaction and refused with the same
  explanation (ADR-0020, ADR-0021).

  Background:
    Given Repository "github.com/acme/payments" owned by Team "platform-team"
    And Repository "github.com/acme/payments" OWNS_RESOURCE CloudResource "aws:arn:aws:lambda:eu-west-1:1:function:payments-api" with confidence 0.95 inferred

  Scenario: The tools are generated from the registry
    When an MCP client lists the tools
    Then the tools include "describe_ontology, find_node, resolve_node, get_node, list_edges, traverse, blast_radius, who_owns, why_deploy_failed, context_pack, evaluate_policy"
    And there is an upsert tool for every node type the registry lets a person write, and none for its meta types
    And the tool "upsert_Service" lists every property of "Service" in the registry, with its required flags
    And the tool "traverse" offers every edge type the registry declares
    And the tool "context_pack" offers every template the registry declares

  Scenario: An identifier in any form resolves to one node
    When an MCP client calls "resolve_node" with:
      """
      {"identifier": "git@github.com:Acme/Payments.git"}
      """
    Then the tool succeeds
    And the tool result field "result.id" is "Repository:github.com/acme/payments"

  Scenario: A node can be found by part of its name
    When an MCP client calls "find_node" with:
      """
      {"query": "payments", "type": "CloudResource"}
      """
    Then the tool succeeds
    And the tool result lists the node "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"

  Scenario: The blast radius carries its paths and the facts to cite
    When an MCP client calls "blast_radius" with:
      """
      {"nodeId": "Repository:github.com/acme/payments", "depth": 2, "minConfidence": 0.5}
      """
    Then the tool succeeds
    And the tool result has "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api" affected at confidence 0.95
    And the citations include "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"

  Scenario: Who owns a resource, through the repository that owns it
    When an MCP client calls "who_owns" with:
      """
      {"nodeId": "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"}
      """
    Then the tool succeeds
    And the tool result names the owner "Team:platform-team"

  Scenario: A context pack is a tool
    When an MCP client calls "context_pack" with:
      """
      {"startId": "Repository:github.com/acme/payments", "template": "change-impact", "budget": {"maxNodes": 10}, "format": "json"}
      """
    Then the tool succeeds
    And the tool result field "result.template" is "change-impact"
    And the citations include "Repository:github.com/acme/payments"

  Scenario: A refusal is explanatory, in the API's own words
    When an MCP client calls "upsert_Repository" with:
      """
      {"props": {"url": "https://github.com/acme/ledger", "topics": [], "codeowners": []}}
      """
    Then the tool fails with an error starting "invalid"
    And the tool error contains "defaultBranch is required"

  Scenario: An upsert creates a node, and a second one updates it
    When an MCP client calls "upsert_Service" with:
      """
      {"props": {"name": "ledger-api", "tier": "gold"}}
      """
    Then the tool succeeds
    And the tool result field "result.key" is "ledger-api"
    When an MCP client calls "upsert_Service" with:
      """
      {"props": {"name": "ledger-api", "tier": "silver"}}
      """
    Then the tool succeeds
    And the tool result field "result.props.tier" is "silver"

  Scenario: A tool call is decided by the policy that decides the REST request
    When "vera" with scopes "graph:read graph:write" and roles "viewer" calls "upsert_Team" with:
      """
      {"props": {"name": "ledger-team"}}
      """
    Then the tool fails with an error starting "forbidden"
    And the tool error contains "the role viewer may not create Team"

  Scenario: A tool call is redacted as the REST read is
    Given a Team named "secretive" with email "secretive@acme.example" exists
    When "vera" with scopes "graph:read" and roles "viewer" calls "get_node" with:
      """
      {"type": "Team", "key": "secretive"}
      """
    Then the tool succeeds
    And the tool result has no field "result.props.email"
    And the tool result field "result.redacted[0]" is "email"

  Scenario: A deregistered agent is refused before any tool runs
    Given an agent "copilot" registered by a user and owned by "platform-team"
    And the agent "copilot" was deregistered
    When the agent "copilot" lists the tools over MCP
    Then the MCP request is refused with status 403 and error "unregistered service principal"
