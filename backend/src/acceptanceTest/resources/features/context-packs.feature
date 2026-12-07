Feature: Context packs an agent can put in a prompt
  An agent assembling a prompt has a fixed budget of tokens, needs the most relevant facts first and
  needs an id it can quote for every statement (#79). A context pack (#96) is the server's answer:
  a bounded subgraph around one or more anchors, ranked by distance, confidence, recency and type,
  cut to a budget in tokens or bytes, and rendered by rules as Markdown, JSON-LD or JSON. Every node
  and edge carries a citation id, [n1] or [e1], and a manifest says what was left out and why.

  A pack is read through the authorisation policy like any other read (ADR-0020): a node the caller
  may not see is never a candidate, so it costs no budget and cannot leak as a stub, and a property
  above their clearance is taken out before anything is rendered.

  Background:
    Given a Team "platform-team" exists
    And an agent "copilot" registered by a user and owned by "platform-team"
    And the agent "copilot" holds the role "agent-reader"
    And the pack graph has Repository "github.com/acme/payments" OWNED_BY Team "payments-team" at confidence 1.0, observed "2026-09-10T00:00:00Z"
    And the pack graph has Repository "github.com/acme/payments" DEPENDS_ON Repository "github.com/acme/shared-lib" as a library at confidence 0.95, inferred
    And the pack graph has Repository "github.com/acme/payments" OWNS_RESOURCE CloudResource "aws:arn:aws:rds:eu-west-1:1:db:payments" at confidence 0.4, inferred
    And the pack graph has Repository "github.com/acme/web" DEPENDS_ON Repository "github.com/acme/payments" as a library at confidence 0.9
    And the restricted ServicePrincipal "copilot" is linked to Repository "github.com/acme/payments"

  Scenario: A pack fits its budget and lists what was cut
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "depth": 2, "budget": {"maxTokens": 200}, "format": "markdown"}
      """
    Then the response status is 200
    And the pack's content type is "text/markdown"
    And the pack's estimated tokens are at most 200
    And the manifest includes fewer nodes than it had candidates
    And the manifest's excluded.overBudget is not empty
    And the manifest's excluded.belowConfidence is 1

  Scenario: The anchor and its owner come first
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "budget": {"maxTokens": 2000}, "format": "markdown"}
      """
    Then the response status is 200
    And the pack's first node heading is "## [n1] Repository github.com/acme/payments  (anchor)"
    And "[n2] Team payments-team" appears in the pack before "Repository github.com/acme/shared-lib"
    And the pack's line for the DEPENDS_ON edge to "github.com/acme/shared-lib" contains "conf=0.95, inferred"
    And the manifest cites "n1" as "Repository:github.com/acme/payments"

  Scenario: Restricted nodes never consume budget or appear as stubs
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "nodeTypes": ["Repository", "Team", "CloudResource", "ServicePrincipal"],
       "include": {"stubs": true}, "budget": {"maxTokens": 2000}, "format": "markdown"}
      """
    Then the response status is 200
    And the pack does not contain "ServicePrincipal"
    And the manifest's excluded.byPolicy is 1

  Scenario: A property above the caller's clearance is redacted before it is rendered
    When copilot requests a context pack:
      """
      {"anchors": ["Team:payments-team"], "include": {"properties": "all"}, "budget": {"maxTokens": 2000}, "format": "markdown"}
      """
    Then the response status is 200
    And the pack does not contain "payments-team@acme.example"
    And the pack contains "- redacted: email"

  Scenario: Output is deterministic
    When copilot requests the same context pack twice:
      """
      {"anchors": ["Repository:github.com/acme/payments", "Repository:github.com/acme/web"], "budget": {"maxTokens": 2000}, "format": "markdown"}
      """
    Then the two packs are byte-identical and their manifests' packHash values are equal

  Scenario: Historical packs use asOf
    Given the pack graph's DEPENDS_ON edge from "github.com/acme/payments" to "github.com/acme/shared-lib" was retired at "2026-09-12T00:00:00Z"
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "budget": {"maxTokens": 2000}, "format": "markdown", "asOf": "2026-09-11T00:00:00Z"}
      """
    Then the response status is 200
    And the pack contains "Repository github.com/acme/shared-lib"
    And the pack contains "asOf 2026-09-11T00:00:00Z"
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "budget": {"maxTokens": 2000}, "format": "markdown"}
      """
    Then the response status is 200
    And the pack does not contain "shared-lib"

  Scenario: JSON-LD carries the ontology context
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "budget": {"maxTokens": 2000}, "format": "jsonld"}
      """
    Then the response status is 200
    And the pack's content type is "application/ld+json"
    And the pack's @context defines every edge type its @graph uses
    And the pack's @graph contains "sdlc:Repository:github.com/acme/payments"
    When I GET "/api/v1/ontology/context.jsonld"
    Then the response status is 200
    And the context document defines the edge type "DEPENDS_ON" as a link

  Scenario: JSON carries the subgraph and the manifest together
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "budget": {"maxTokens": 4000}, "format": "json"}
      """
    Then the response status is 200
    And the JSON pack's node "Repository:github.com/acme/payments" is cited as "n1"
    And the JSON pack's inline manifest cites "n1" as "Repository:github.com/acme/payments"

  Scenario: A template pack can be cut to a token budget
    When copilot requests a context pack:
      """
      {"startId": "Repository:github.com/acme/shared-lib", "template": "change-impact", "budget": {"maxTokens": 400}, "format": "markdown"}
      """
    Then the response status is 200
    And the pack's first node heading is "## [n1] Repository github.com/acme/shared-lib  (anchor)"
    And the pack contains "Repository github.com/acme/payments"
    And the pack's estimated tokens are at most 400

  Scenario: Budget above the hard cap is refused
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments"], "budget": {"maxTokens": 50000}}
      """
    Then the response status is 400
    And the refused field is "budget.maxTokens"

  Scenario: An unknown anchor is named
    When copilot requests a context pack:
      """
      {"anchors": ["Repository:github.com/acme/payments", "Repository:github.com/acme/nowhere"], "budget": {"maxTokens": 500}}
      """
    Then the response status is 404
    And the missing anchors are "Repository:github.com/acme/nowhere"

  Scenario: MCP context_pack answers the Markdown and its manifest
    When the agent "copilot" calls the MCP tool "context_pack" with:
      """
      {"anchors": ["github.com/acme/payments"], "budget": {"maxTokens": 500}}
      """
    Then the tool succeeds
    And the tool's first content is Markdown starting "# Context pack"
    And the tool's second content is the manifest, citing "Team:payments-team"
    And the citations include "Team:payments-team"

  Scenario: find_node points an agent at context_pack
    When the agent "copilot" calls the MCP tool "find_node" with:
      """
      {"query": "payments", "type": "Repository"}
      """
    Then the tool succeeds
    And the tool result field "hint" contains "context_pack"
