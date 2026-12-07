Feature: Work items become live and regressed through deployments
  A consumer that wants to know "is task CH-42 live in production" should not have to follow every
  Deployment, walk DEPLOYED_TO, CONTAINS and IMPLEMENTS itself and diff each deployment against the
  one before it in the same environment (#89, ADR-0024). The graph has every fact, so it publishes
  the derived events once, on the change feed of #76: a work item went live, regressed, a failed
  deployment carried it, or a deployment's lineage is unknown so silence means nothing.

  Each derived event has an id made from what it is about, so deriving the same deployment twice
  adds nothing, and the feed, the stream and webhooks carry it like any other event. A consumer
  that missed some reconciles from the work item's status, which the same derivation computes.

  Background:
    Given the change log is empty
    And a Change "a1b2c3" IMPLEMENTS ExternalWorkItem "chorus://task/01JABC"
    And Artifact "payments:1.4.0" CONTAINS Change "a1b2c3"
    And Artifact "payments:1.3.0" does not contain Change "a1b2c3"
    And Environment "production" has tier "production"

  Scenario: First successful deployment makes the work item live
    When a Deployment of "payments:1.4.0" to "production" with status "succeeded" is upserted
    Then the change feed contains one "work_item.live" event for "chorus://task/01JABC" in "production"
    And that event names the change "a1b2c3", the deployment, tier "production" and status "SUCCESS"
    And GET /api/v1/work-items/status for "chorus://task/01JABC" shows "production": "live"

  Scenario: Replaying the same deployment emits nothing
    Given a Deployment of "payments:1.4.0" to "production" with status "succeeded" has been upserted
    When the same Deployment upsert is applied again
    Then the change feed still contains exactly one "work_item.live" event for that work item

  Scenario: A rollback regresses the work item
    Given "payments:1.4.0" is live in "production"
    When a Deployment of "payments:1.3.0" to "production" with status "succeeded" is upserted
    Then the change feed contains one "work_item.regressed" event for "chorus://task/01JABC" in "production"
    And GET /api/v1/work-items/status for "chorus://task/01JABC" shows "production": "regressed"

  Scenario: A failed deployment names what it was carrying
    When a Deployment of "payments:1.4.0" to "staging" with status "failed" is upserted
    Then the change feed contains one "deployment.failed" event listing work item "chorus://task/01JABC"
    And the change feed contains no "work_item.live" event

  Scenario: Unknown lineage is reported, not silent
    Given Artifact "payments:9.9.9" has no CONTAINS edges
    When a Deployment of "payments:9.9.9" to "production" with status "succeeded" is upserted
    Then the change feed contains one "deployment.lineage_unknown" event and no "work_item.*" events
    And GET /api/v1/work-items/status for "chorus://task/01JABC" shows "production": "unknown"

  Scenario: A deployment the pipeline reports carries its provenance to the event
    When the pipeline reports "payments:1.4.0" deployed to "production" with status "SUCCESS" from run "https://github.com/acme/payments/actions/runs/7"
    Then the change feed contains one "work_item.live" event for "chorus://task/01JABC" in "production"
    And that event has sourceSystem "github-actions", a syncRunId and sourceId "https://github.com/acme/payments/actions/runs/7"

  Scenario: The feed is filtered by event kind and environment tier
    Given "payments:1.4.0" is live in "production"
    And a Deployment of "payments:1.4.0" to "staging" with status "succeeded" has been upserted
    When I GET the change feed with ops "work_item.live" and environmentTiers "production"
    Then every event returned is a "work_item.live" event in tier "production", and there is one

  Scenario: Webhook subscriptions filter by tier
    Given an outbound webhook subscribed to "work_item.live" with environmentTier "production"
    When a work item goes live in "staging"
    Then no webhook delivery is made
    When it goes live in "production"
    Then one webhook delivery is made, carrying only the "work_item.live" event in "production"

  Scenario: The status of a work item the graph does not hold is not found
    When I GET /api/v1/work-items/status for "chorus://task/nothing"
    Then the response status is 404
    And the body names the missing node "ExternalWorkItem:chorus://task/nothing"
