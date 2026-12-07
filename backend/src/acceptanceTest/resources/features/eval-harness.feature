Feature: Answer-quality evaluation harness
  The harness (#32, ADR-0027) holds the graph's answers to golden questions. It seeds fixtures through
  the graph store, never a connector, registers its agent, asks each question through the agent query
  API the way an agent does (or /graphql, as a person), and scores the answer: node precision, recall
  and F1, the same over typed relationships, and recall weighted by the confidence the answer gave.
  A question or query type below its threshold, a forbidden node returned, or a score that fell more
  than the tolerance below the baseline fails the run.

  These scenarios run the harness in-process against a tiny golden set under
  src/acceptanceTest/resources/eval; eval/ holds the full one, which ./gradlew evalTest runs.

  Scenario: Golden question passes with a correct graph
    Given fixtures "core" and "aws-prod" are loaded
    And question "q-blast-radius-payments-lambda" expects the Lambda, the ServiceNow CI and repo "web"
    When the eval runner executes the question
    Then node precision is 1.0 and node recall is 1.0 and the question passes

  Scenario: Missing inferred edge lowers recall below threshold and fails
    Given fixtures "core" and "aws-prod" are loaded
    And the OWNS_RESOURCE edge to the Lambda is absent from the fixtures
    When the eval runner executes "q-blast-radius-payments-lambda"
    Then node recall is below 0.9 and the run fails with the question listed under "failures"

  Scenario: Forbidden node in the answer is a hard failure
    Given fixtures "core" and "aws-prod" are loaded
    And the fixtures link "github.com/acme/billing" to the Lambda with confidence 0.4 and inferred true
    And the question sets minConfidence 0.5 and forbids "github.com/acme/billing"
    When the eval runner executes the question
    Then "github.com/acme/billing" is not returned and the question passes
    When the question lowers minConfidence to 0.3
    And the eval runner executes the question
    Then "github.com/acme/billing" is returned and the run fails with reason "forbidden node"

  Scenario: Policy-filtered question scores against the filtered expectation
    Given fixtures "core" and "aws-prod" are loaded
    And question "q-neighbourhood-viewer" runs as subject kind "user" role "viewer" and does not expect ServicePrincipal nodes
    When the eval runner executes the question
    Then precision is 1.0 and the ServicePrincipal node is counted neither as missing nor unexpected

  Scenario: Regression against baseline fails CI
    Given fixtures "core" and "dependents" are loaded
    And eval/baseline.json records blastRadius recall 0.95
    And the current run scores blastRadius recall 0.90 (above the absolute threshold 0.85)
    When the eval suite completes
    Then the suite fails with reason "regression > 0.02 vs baseline"

  Scenario: Report is published and visible
    Given fixtures "core" and "aws-prod" are loaded
    And eval.publish is true
    When the eval suite completes successfully
    Then GET /api/v1/eval/latest returns overall.f1 and byType.blastRadius.recall
    And GET /api/v1/eval/runs lists the run
