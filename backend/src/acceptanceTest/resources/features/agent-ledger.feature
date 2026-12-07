Feature: Agent decision ledger
  The agent query API audits what an agent asked (#31); the ledger records what it did with the
  answer (#78, ADR-0026). An agent opens a run, records each decision it makes inside it - the pull
  request it opened, the deployment it promoted, the change it declined - with the facts it cited,
  stamped with the confidence it saw them at, and finishes the run. A deployment, pull request,
  incident or proposal that names a decision's correlation id is linked to it as its outcome, so
  "what have agents done to this repository" and "was the graph's answer right, judged by what
  happened next" both have an answer.

  Background:
    Given an API key "copilot" with kind "agent" and role "agent-reader"
    And Repository "github.com/acme/payments" DEPENDS_ON "github.com/acme/shared-lib" with confidence 0.95
    And Repository "github.com/acme/payments" owned by Team "payments-team"

  Scenario: A run records a decision with citations stamped with what was seen
    When copilot POSTs /api/v1/agent-runs with goal "bump shared-lib in payments" and host "github-actions"
    And copilot POSTs a decision to act "open-pr" on "Repository:github.com/acme/payments" with rationale "1 dependent, confidence 0.95" citing "Repository:github.com/acme/shared-lib" from "blastRadius"
    Then the response status is 201 with a decisionRef
    And the decision's citation of "Repository:github.com/acme/shared-lib" has confidenceSeen 0.95 and query "blastRadius"

  Scenario: A decision citing a node the graph does not hold is refused
    Given copilot has an open run
    When copilot POSTs a decision to act "open-pr" on "Repository:github.com/acme/payments" with rationale "1 dependent" citing "Repository:github.com/acme/nowhere" from "blastRadius"
    Then the response status is 404 and missing names "Repository:github.com/acme/nowhere"

  Scenario: Queries inside a run are captured automatically
    Given copilot has an open run
    When copilot POSTs /graphql/agent nodeNeighbourhood for "Repository:github.com/acme/payments" with header X-Sdlc-Run-Id set to the run
    And copilot records a decision with cites "auto"
    Then the decision CITES "Team:payments-team"

  Scenario: A run another key owns cannot be written to
    Given copilot has an open run
    And an API key "other-bot" with kind "agent" and role "agent-reader"
    When other-bot POSTs /graphql/agent nodeNeighbourhood for "Repository:github.com/acme/payments" with header X-Sdlc-Run-Id set to the run
    Then the response status is 403

  Scenario: A user cannot start a run
    Given a user "alice" with role "admin"
    When alice POSTs /api/v1/agent-runs
    Then the response status is 403

  Scenario: A run is finished once
    Given copilot has an open run
    When copilot finishes the run with status "succeeded"
    Then the response status is 200 and the run's status is "succeeded"
    When copilot finishes the run with status "failed"
    Then the response status is 409

  Scenario: An outcome is linked by correlation id
    Given a decision with decisionRef "d-123" acted on the payments repository
    When a deployment is ingested for an artifact built from "github.com/acme/payments" with decisionRef "d-123" and status "FAILED"
    Then the Deployment has an OUTCOME_OF edge to the decision with outcomeKind "deployment.failed"

  Scenario: A commit trailer names the decision
    Given a decision with decisionRef "d-456" acted on the payments repository
    When a deployment is ingested for an artifact built from "github.com/acme/payments" with trailer "Sdlc-Decision" for "d-456" and status "SUCCESS"
    Then the Deployment has an OUTCOME_OF edge to the decision with outcomeKind "deployment.succeeded"

  Scenario: An unknown correlation id is counted, not linked
    When a deployment is ingested for an artifact built from "github.com/acme/payments" with decisionRef "no-such-decision" and status "SUCCESS"
    Then the metric "sdlc_agent_outcomes_unmatched_total" is at least 1

  Scenario: Agent activity is visible on the node
    Given a decision with decisionRef "d-123" acted on the payments repository
    And a deployment was ingested for an artifact built from "github.com/acme/payments" with decisionRef "d-123" and status "FAILED"
    When I GET /api/v1/graph/agent-activity?nodeId=Repository:github.com/acme/payments
    Then items contains the "open-pr" decision by "copilot" with one outcome "deployment.failed"

  Scenario: Why-deploy-failed shows the preceding decision
    Given a decision with decisionRef "d-123" acted on the payments repository
    And a deployment was ingested for an artifact built from "github.com/acme/payments" with decisionRef "d-123" and status "FAILED"
    When I ask why the ingested deployment failed
    Then precedingDecisions contains the "open-pr" decision with rationale "1 dependent, confidence 0.95"

  Scenario: The admin screen's reads list the run with its decisions
    Given a decision with decisionRef "d-123" acted on the payments repository
    When I GET /api/v1/agent-runs?agentId=copilot
    Then the runs list holds the run with status "running" and 1 decision
    When I GET the run
    Then the run holds the "open-pr" decision

  Scenario: The decision is recorded over MCP with the trailer to paste
    When the agent "copilot" lists the tools over MCP with its role
    Then the tools include "start_run"
    And the tools include "record_decision"
    And the tools include "finish_run"
    When the agent "copilot" starts a run over MCP with goal "bump shared-lib in payments"
    And the agent "copilot" records over MCP a decision to act "open-pr" on "Repository:github.com/acme/payments" citing "Repository:github.com/acme/shared-lib"
    Then the tool succeeds
    And the tool result field "result.trailer" starts with "Sdlc-Decision: "
    When the agent "copilot" finishes the run over MCP with status "succeeded"
    Then the tool succeeds

  Scenario: Unfinished runs are abandoned
    Given a run started 7 hours ago with run-timeout PT6H
    When the abandonment job runs
    Then the run's status is "abandoned"
