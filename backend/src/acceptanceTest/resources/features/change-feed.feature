Feature: Graph change feed
  Every write to the graph is logged in the same transaction as the write itself, as a ChangeEvent
  with a gap-free, ever-increasing sequence (#76, ADR-0023). A client reads the log a page at a time
  from a cursor, follows it as a Server-Sent Events stream, or has it delivered to a webhook it
  subscribed, signed and retried. An event names what changed and which properties, never their
  values, and every reader sees only the events the authorisation policy lets them see.

  Background:
    Given a Team named "platform-team" exists
    And an agent "copilot" registered by a user and owned by "platform-team"
    And the agent "copilot" holds the role "agent-reader"
    And a user "ops" with role "operator"
    And the change log is empty

  Scenario: Every mutation is logged in order
    When Repository "github.com/acme/payments" is created
    And Team "platform" is created
    And an OWNED_BY edge is stated from Repository "github.com/acme/payments" to Team "platform"
    Then GET /api/v1/changes returns 3 events with strictly increasing sequence
    And event 3 has op "edge.created", edge type "OWNED_BY" and changedProperties ""

  Scenario: Resuming from a cursor returns only later events
    Given Teams "alpha", "beta" and "gamma" were created
    And the latest sequence is 3
    When Repository "github.com/acme/web" is created
    And copilot GETs "/api/v1/changes?cursor=3"
    Then exactly one event is returned, with targetKey "github.com/acme/web"
    And the body field "nextCursor" is 4

  Scenario: Property values never travel in the feed
    Given Repository "github.com/acme/payments" is created
    When the description of Repository "github.com/acme/payments" is updated to "contains secret"
    And copilot GETs "/api/v1/changes?cursor=1"
    Then event 2 has op "node.updated" and changedProperties "description"
    And the body does not contain "contains secret"

  Scenario: Retiring, restoring and deleting are logged as such
    Given Team "sunset" is created
    When Team "sunset" is retired
    And Team "sunset" is stated as current again
    And Team "sunset" is deleted
    And copilot GETs "/api/v1/changes?cursor=0"
    Then the ops are "node.created, node.retired, node.restored, node.deleted"

  Scenario: Restricted changes are filtered for the subject
    Given an agent "sentinel" registered by a user and owned by "platform-team"
    When copilot GETs "/api/v1/changes?cursor=0"
    Then no event has targetType "ServicePrincipal"
    And the body field "truncatedByPolicy" is 1
    When "root" with role "admin" GETs "/api/v1/changes?cursor=0"
    Then an event has targetType "ServicePrincipal" and targetKey "sentinel"
    And the body field "truncatedByPolicy" is 0

  Scenario: An expired cursor is refused, not silently skipped
    Given events older than the retention window have been archived and oldestSequence is 100
    When copilot GETs "/api/v1/changes?cursor=50"
    Then the response status is 410
    And the body field "error" is "cursor expired"
    And the body field "oldestSequence" is 100

  Scenario: The archive trims events older than the retention window
    Given Teams "alpha", "beta" and "gamma" were created
    And events 1 and 2 occurred 40 days ago
    When an admin runs the archive
    And copilot GETs "/api/v1/changes?cursor=0"
    Then the response status is 410
    And the body field "oldestSequence" is 3

  Scenario: SSE stream resumes with Last-Event-ID
    Given Teams "alpha", "beta" and "gamma" were created
    And Team "delta" is created
    And copilot is connected to the change stream from cursor 3 and has received event id 4
    When the stream connection drops and copilot reconnects with Last-Event-ID 4
    And Repository "github.com/acme/api" is created
    Then copilot receives exactly one event, with id 5 and event "node.created"

  Scenario: A stream client too far behind is told it lagged
    Given Teams "a1", "a2", "a3", "a4", "a5", "a6" and "a7" were created
    When copilot connects to the change stream from cursor 0
    Then copilot receives a "lagged" event naming oldestAvailable 1, and the stream ends

  Scenario: Webhook subscription delivers a signed batch and retries on failure
    Given ops created a subscription for types "Repository" to the fake receiver
    And the fake receiver answers 500 to its first request
    When Repository "github.com/acme/billing" is created
    Then the receiver eventually receives a POST with a valid X-Sdlc-Signature and one event for "github.com/acme/billing"
    And the subscription's deliveries list shows one failed and one successful attempt
    And the subscription's lastDeliveredSequence equals the event's sequence

  Scenario: A subscription is dead-lettered after repeated failure
    Given the fake receiver always answers 503
    And the change feed gives up after 3 attempts
    And ops created a subscription for types "Repository" to the fake receiver
    When Repository "github.com/acme/ledger" is created
    Then the subscription is eventually disabled with deadLetteredAt set after 3 attempts

  Scenario: Subscriptions are their creator's own
    Given ops created a subscription for types "Repository" to the fake receiver
    When "vera" with role "operator" lists the subscriptions
    Then no subscription is listed
    When ops lists the subscriptions
    Then 1 subscription is listed, without its secret

  Scenario: Agents cannot create REST subscriptions
    When copilot POSTs a subscription to the fake receiver
    Then the response status is 403

  Scenario: An agent watches the feed through MCP
    Given Repository "github.com/acme/payments" is created
    When an MCP client calls "watch_changes" as copilot with:
      """
      {"cursor": 0, "types": ["Repository"]}
      """
    Then the tool succeeds
    And the tool result field "result.events[0].targetKey" is "github.com/acme/payments"
    And the tool result field "result.nextCursor" is "1"

  Scenario: An expired cursor is a tool error that says where to resync from
    Given events older than the retention window have been archived and oldestSequence is 100
    When an MCP client calls "watch_changes" as copilot with:
      """
      {"cursor": 50}
      """
    Then the tool fails with an error starting "cursor_expired: resync from 100"

  @metrics
  Scenario: The change feed is measured
    Given Repository "github.com/acme/payments" is created
    When I scrape the metrics
    Then the scrape has a "sdlc_changefeed_sequence" series
    And the scrape has a "sdlc_changefeed_stream_clients" series
    And the scrape has a "sdlc_changefeed_deliveries_total" series with label "outcome" set to "delivered"
    And the scrape has a "sdlc_changefeed_deadletters_total" series
    And the scrape has a "sdlc_changefeed_lag_seconds" series
