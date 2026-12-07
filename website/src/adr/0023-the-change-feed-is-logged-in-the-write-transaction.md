<!-- GENERATED FROM docs/adr/0023-the-change-feed-is-logged-in-the-write-transaction.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0023: The change feed is a log written in the write's own transaction

## Status

Accepted. Implemented by [#76](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/76). Builds on
[ADR-0014](/adr/0014-data-lifecycle) (the archive job that trims the log),
[ADR-0020](/adr/0020-one-authorisation-policy-evaluated-in-process) (the policy every reader is
filtered by) and [ADR-0021](/adr/0021-mcp-server-and-persisted-queries-in-the-api) (the MCP tool).

## Context

A client that mirrors the graph, an agent that reacts to a change, or a team that wants to hear
when its service's dependencies move, all have to poll the graph today and diff what they see.
[#76](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/76) asks for the graph to say what changed instead:

- a durable log of changes, in order, that a client can resume from without missing one;
- the same log as a page, as a stream, and as webhooks;
- filtered by the policy as the reader, so the feed reveals nothing the graph would not;
- names of the properties that changed, never their values.

The hard part is the order. A log written after the write commits can lose a change when the
process dies between the two, and a sequence taken from a clock or an id can be read out of order
by a client while an earlier write is still committing.

## Decision

### One counter, taken inside the write

Every mutating Cypher statement ends with a fragment (`ChangeLogCypher.emit`) that, in the same
statement and so the same transaction:

1. drops the changes to types the log excludes (`changefeed.exclude-types`: the bookkeeping types,
   and the feed's own);
2. stops if nothing is left, so a write that changed nothing logs nothing and takes no lock;
3. merges the single `ChangeFeed` node and writes to it **before** reading its `sequence`, which
   takes its write lock, so concurrent writers queue on it;
4. adds the number of changes to the sequence, and creates one `ChangeEvent` node for each.

The sequence is therefore gap-free and in commit order: a writer that rolls back releases the lock
without moving the counter, and a reader never sees sequence `n + 1` before `n`, because `n + 1`
could not be taken until `n` committed. The fragment comes last in each statement, after every
other lock the statement takes, so the counter's lock cannot be part of a deadlock cycle. The cost
is that writes that change something are serialised on one node for the end of their statement.
`Neo4jChangeLogIT` checks this with eight concurrent writers and a rollback.

Writes that run several statements in one driver transaction (the node merge, the ontology
version) use the same fragment standalone. Nothing is published to a listener while the lock is
held: the log is read by polling, never pushed from inside the write, so the race fixed in PR #232
(a synchronous listener running inside the writer) cannot recur.

### What is logged

| Write | Events |
| --- | --- |
| A node created, changed, retired or restored | `node.created`, `node.updated`, `node.retired`, `node.restored`; none when nothing changed |
| A node deleted | `edge.deleted` for each of its edges, then `node.deleted` |
| A node renamed | `node.updated`, with `key` among the changed properties |
| An edge created or changed | `edge.created`, `edge.updated` (a declared property changed, or it closed or reopened) |
| An edge deleted | `edge.deleted` |
| A full sync's reconciliation, or the lifecycle API, retiring a node | `node.retired` |
| A merge | `node.retired` for the source (`mergedInto`) and `node.updated` for the target |
| A service principal saved | as for a node |
| A new ontology version loaded (FR9) | `node.updated` on `Ontology:<version>` |

An event names its target (an edge's from end, with the edge's type and both ends), the names of
the properties that changed, who made the change (the provenance's writer, else the request's
subject, else `system`), the source system and the sync run. Property values are never logged, so
the log holds nothing more sensitive than the fact that something changed.

`proposal.accepted` and `proposal.rejected` are in the vocabulary so a client can rely on it, but
nothing emits them until proposals ([#74](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/74)) exist.

### Three ways to read it, one shape

- `GET /api/v1/changes?cursor=&since=&limit=&types=&edgeTypes=&keyPrefix=&nodeId=&depth=`: a page
  after the cursor, from a time, or the latest. `nextCursor` is the last event **read**, kept or
  not, so a reader whose filter matched nothing still moves on.
- `GET /api/v1/changes/stream`: the same as Server-Sent Events. The id is the sequence, so a
  browser's `EventSource` resumes with `Last-Event-ID` on its own. The stream sends `: connected`
  at once, `: heartbeat` every 15 seconds when quiet, `reconnect` after an hour (so the client is
  authorised again), and `lagged` with `oldestAvailable` to a client more than 10 000 events behind,
  which it then lets go of rather than buffer for.
- Webhooks (`/api/v1/subscriptions`), below.

A page, a stream event and a webhook batch carry the same JSON (`ChangeEventWire`). A cursor older
than the log is `410 {"error": "cursor expired", cursor, oldestSequence}`, never moved forward silently.

### Filtered by the policy as the reader

Events are read in batches, filtered by the reader's own filters, then put to the policy as one
batch decision of the reader on each event's target type and key, as a node read would be. An edge
needs both ends visible. Withheld events are counted (`truncatedByPolicy`) but not named. The
neighbourhood filter (`nodeId`, `depth` 1 or 2) is read from the graph once a page, up to 5 000
nodes; an event let through because the walk was cut short is marked `filterTruncated`.

### Webhooks

A subscription is a `Subscription` node (confidential): a name, an `https` URL, filters, and the
cursor it has been delivered to. It starts at the head of the log. Its secret, 32 random bytes,
is shown once when it is made and kept beside it on an undeclared node with a snapshot of its
owner's roles, scopes and teams, so delivery reads as the owner.

The dispatcher runs every 5 seconds. For each due subscription it reads the next page as the owner,
at most 50 events, and posts `{subscriptionId, events}` with:

- `X-Sdlc-Signature: sha256=<hex HMAC-SHA256 of the body under the secret>`;
- `X-Sdlc-Sequence-Range: <first>-<last>`;
- `X-Sdlc-Delivery-Id`, a UUID derived from the subscription and the range, the same on a retry.

Only a 2xx moves the cursor. A failure backs off (5 s, 30 s, 2 min, 10 min, then hourly), and after
8 failures in a row the subscription is dead-lettered: disabled, with `deadLetteredAt`. A
subscription whose cursor has fallen out of the log is dead-lettered at once, since it can never
catch up. Every attempt is recorded (the last 100 are kept) and listed at
`/api/v1/subscriptions/{id}/deliveries`. Delivery is at least once.

The URL is checked when the subscription is made and again before every delivery: `https` only,
and no address that resolves to loopback, link-local, private, carrier-grade NAT or unique-local
ranges, unless the deployment allows them (`changefeed.allow-private-targets`,
`changefeed.allow-insecure-targets`, for a test stack). Redirects are not followed.

### Retention (FR10)

The archive job ([#33](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/33)) trims events older than `changefeed.retention` (30 days)
when it runs in `purge` mode, in batches of 10 000, and records the new oldest sequence on the
counter node. A dry run or an export trims nothing. Its result reports `changeEventsTrimmed`.

## Where the issue was open or differed, and what was chosen

| #76 asked or left open | What was built | Why |
| --- | --- | --- |
| An operator deletes subscriptions | An operator creates, lists and reads their own; deleting one takes the `delete` action, which only `admin` holds | The operator role deletes nothing anywhere in the policy; widening it for one type was not worth a special case |
| `ApiKey` subjects, an `ops` admin | Service principals; the `admin` role | The names this codebase uses |
| A hashed secret | Stored as issued, never answered again | HMAC signing needs the secret itself |
| Each edge a retire or merge closes logged | Only the node's retirement | The node's event says what happened; one per edge could be thousands for a full sync's reconciliation |
| The archive's own purge logged | Not logged | It removes closed facts and old events; logging the trim would grow the log it trims |
| A subscription id label on the metrics | No per-subscription labels | Unbounded cardinality; the delivery log answers per subscription |
| Agent subscriptions over MCP | Refused over REST (`agents.subscriptions`); no MCP tool | Deferred: an agent follows the feed with `watch_changes` |
| Invalidate `describe_ontology`'s cache on FR9 | Nothing to invalidate | No cache exists on this branch |
| A revoked user's subscription stops | Stops when the owner's principal is gone; a user's roles are the snapshot taken at creation | A user's role changes are not observable to the API between requests |
| Several API instances | One dispatcher per instance; assumes one instance | The deployment runs one; a lease is needed before it runs more |
| Derived events ([#89](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/89)) | Built on this log as its outbox ([ADR-0024](/adr/0024-derived-lifecycle-events-are-published-by-the-graph)) | `ChangeOp` and the emitter took the new ops without a schema change |

## Consequences

- A client can mirror the graph, or react to it, by remembering one number.
- Every write that changes something takes the counter's lock for the end of its statement, which
  bounds write throughput by that lock. The connectors' writes are batched, which keeps it modest;
  if it ever matters, the counter can be sharded by allocating ranges.
- The log grows with every write until the archive purges it, and only a deployment that purges
  trims it.
- DNS can change between the check of a webhook's address and the request (a rebinding attack).
  The check before every delivery narrows the window but does not close it; pinning the resolved
  address on the request would.
- Running two API instances would deliver every webhook twice (at least once still holds) until the
  dispatcher takes a lease.
