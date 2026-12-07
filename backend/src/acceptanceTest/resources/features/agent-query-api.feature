Feature: Agents ask the graph through persisted GraphQL queries
  POST /graphql/agent answers only queries registered ahead of time under graphql/persisted/,
  addressed by the SHA-256 of their text or by their name (#31). Every document is a query, so the
  endpoint can never write; it runs through the same authorisation policy and the same redaction as
  /graphql, and every answer says how fresh and how complete it is.

  The endpoint is for principals acting on their own: agents, services and the anonymous reader of
  a read-only instance. A person queries /graphql, where the same documents run.

  Background:
    Given Repository "github.com/acme/payments" owned by Team "platform-team"
    And Repository "github.com/acme/payments" OWNS_RESOURCE CloudResource "aws:arn:aws:lambda:eu-west-1:1:function:payments-api" with confidence 0.95 inferred
    And an agent "copilot" registered by a user and owned by "platform-team"

  Scenario: The registered queries are listed with their variables
    When the agent "copilot" lists the persisted queries
    Then the response status is 200
    And the persisted queries include "findNode, nodeNeighbourhood, blastRadius, whoOwns, whyDeployFailed, recentDeployments, openIncidentsForRepo"
    And the persisted query "whoOwns" takes the variable "nodeId" of type "ID!"

  Scenario: Inline queries are refused
    When the agent "copilot" posts to the agent endpoint:
      """
      {"query": "{ repositories { id } }"}
      """
    Then the response status is 400
    And the body field "error" is "persisted_query_required"

  Scenario: An unknown query is not found
    When the agent "copilot" posts to the agent endpoint:
      """
      {"id": "0000000000000000000000000000000000000000000000000000000000000000"}
      """
    Then the response status is 404
    And the body field "error" is "persisted_query_not_found"

  Scenario: whoOwns answers with the owner, the evidence and how fresh it is
    When the agent "copilot" runs the persisted query "whoOwns" by its hash with variables:
      """
      {"nodeId": "CloudResource:aws:arn:aws:lambda:eu-west-1:1:function:payments-api"}
      """
    Then the response status is 200
    And the answer names the owner "Team:platform-team" via "OWNED_BY_REPO" at confidence 0.95
    And the answer's meta names the persisted query "whoOwns" and the policy revision
    And the answer's meta reports freshness

  Scenario: The APQ form is accepted too
    When the agent "copilot" runs the persisted query "findNode" in the APQ form with variables:
      """
      {"id": "Repository:github.com/acme/payments"}
      """
    Then the response status is 200
    And the answer field "data.node.key" is "github.com/acme/payments"

  Scenario: People use /graphql, not the agent endpoint
    When "alice" with scopes "graph:read" and roles "viewer" runs the persisted query "whoOwns"
    Then the response status is 403
    And the body field "policy" is "agents.api"

  Scenario: The policy filters what an agent may see
    Given the agent "copilot" holds the role "agent-reader"
    When the agent "copilot" runs the persisted query "findNode" by its hash with variables:
      """
      {"id": "ServicePrincipal:copilot"}
      """
    Then the response status is 200
    And the answer field "data.node" is null
    And the answer's meta says 1 node was hidden by the policy
