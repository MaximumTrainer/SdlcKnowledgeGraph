<!-- GENERATED FROM docs/adr/0024-derived-lifecycle-events-are-published-by-the-graph.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0024: Derived lifecycle events are published by the graph, not recomputed by consumers

## Status

Accepted. Implemented by [#89](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/89). Builds on
[ADR-0023](/adr/0023-the-change-feed-is-logged-in-the-write-transaction) (the change feed the events
are logged on) and on change lineage ([#85](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/85)), which they follow.

## Context

The change feed (#76) says that a Deployment, an artifact's DEPLOYED_TO or a placement changed. A
consumer that wants to know "is task CH-42 live in production" would still have to walk from the
deployment to its artifacts, their changes and the work items those implement, and diff the result
against the deployment before it to the same environment. Every consumer would write that walk,
and each would get it a little wrong: two services deployed to one environment read as a rollback of
each other, a rollback that makes an old change live again, a deployment whose artifact says nothing
of its changes read as "nothing changed".

The graph is the only place that holds all the facts, so it publishes the outcome once:

- `work_item.live`: a successful deployment carries a change implementing the work item that the
  deployment before it did not;
- `work_item.regressed`: a successful deployment no longer carries a change implementing it that the
  deployment before it did (a rollback or a revert);
- `deployment.failed`: a failed deployment, naming the work items it would have made live;
- `deployment.lineage_unknown`: a deployment whose artifacts contain no change at all, so silence can
  be told from "nothing changed".

A deployment is not one write. The Deployment node, the artifact's DEPLOYED_TO and the deployment's
TO_ENVIRONMENT are written by separate requests (or separate statements of the ingest), each logged
in its own transaction. Deriving inside any one of them would see the deployment half made.

## Decision

### The change log is the outbox

FR1 allows deriving in the deployment's transaction or in an outbox drained in order. The change log
already is an ordered outbox: it holds only what committed, in commit order, with a gap-free
sequence. So derivation is a drainer of the log, not a hook in a write:

1. A scheduled round (`changefeed.derive-interval`, 1 second) reads the log after the position it
   last reached, at most `changefeed.derive-batch-size` (500) events.
2. It collects each deployment a write in the batch touched: a Deployment created or restored, a
   Deployment whose `status` or `deployedAt` changed, or a deployment edge (the registry's
   `deployedAs` edges, DEPLOYED_TO) or placement edge (TO_ENVIRONMENT) created or updated. Each is
   derived once a batch, in the order of the last write that touched it.
3. For each, it reads the deployment as the graph now holds it, and the deployment before it, and
   derives its events in Kotlin (`WorkItemLifecycleDeriver`, pure).
4. It appends the events and moves its position in **one statement**, and only if the position is
   still where the batch began. Each event goes through the same `ChangeLogCypher.emit` every write
   uses, so it takes its sequence from the same counter, under the same lock.

The position (`derivedThrough`) is kept on the log's own counter node, so a log that is wiped takes
the position with it. Nothing is published to a listener and no lock or flag is held across a call
out, so the race of PR #232 cannot recur: a round that fails, or that loses the compare-and-set to
another, appends nothing, and the next round derives the batch again.

A deployment whose writes have not all committed yet derives nothing (no placement, no artifact):
its later write triggers it again. An event is never derived for a write that did not commit,
because the log holds none.

### Idempotent by id

Each event's id is `sha256` over its kind, work item URI, change sha and deployment id, each followed
by the ASCII unit separator (`\u001F`), so facts that only run together differently never hash
alike; an absent fact is empty. The append skips an event whose id the log already holds, and a
schema index (`changeevent_event_id`) keeps that check cheap. Replaying a Deployment upsert,
restating its edges, or a round reading a batch twice therefore logs nothing new.

### What a deployment is compared with

The deployment before is the latest earlier **successful** deployment of the same **artifact
family** (registry and name, `ghcr.io/acme/payments`) to the same environment whose lineage is
known. Earlier means an earlier `deployedAt`, or the same instant and a smaller id. The family is
what stops a deployment of another service to the same environment reading as a rollback of this
one.

A deployment counts while it is current, or once a newer deployment retired it as superseded
([#90](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/90)): it is then exactly the history the next one is compared with, and its
relationships, closed with it, still say what it was of and where it went. Changes, work items and
the edges between them count only while current, as #85's lineage reads them.

Instants are compared in Kotlin: the API stores a deployment's `deployedAt` as the text it was given
and the ingest stores a date-time, and Cypher does not order the two against each other.

### What each deployment emits

| The deployment | Events |
| --- | --- |
| `SUCCESS`, lineage known | `work_item.live` per work item and change new against the one before; `work_item.regressed` per work item and change the one before carried and this does not |
| `FAILED`, lineage known | one `deployment.failed`, `workItems` the work items its new changes implement |
| `SUCCESS`, lineage unknown | one `deployment.lineage_unknown`, nothing about work items |
| `FAILED`, lineage unknown | `deployment.failed` with no work items, and `deployment.lineage_unknown` |
| Any other status, or none | nothing yet; a later status change triggers it again |

A derived event targets the work item (`ExternalWorkItem`, key its URI) or the deployment, and adds
to the event shape of ADR-0023 `eventId`, `workItemUri`, `changeSha`, `deploymentId`,
`environmentKey`, `environmentTier`, `status`, `deployedAt`, `workItems` (on `deployment.failed`
only), `lineage`, `sourceId` and `causedBy`. It is attributed as the deployment is (FR4): to the
deployment's writer, or `system` for one a scheduled run wrote, with its source system and sync run.

### Read like any other event

A derived event is filtered by the policy as the reader, as any event is, and also needs its
deployment to be visible: a work item's event reveals that the deployment happened. The work items a
`deployment.failed` names are cut to those the reader may see.

The feed, the stream, webhook subscriptions and the `watch_changes` MCP tool take two more filters:
`ops` (each kind, such as `work_item.live`, or a family, such as `work_item.*`) and
`environmentTiers` (`production`, `pre_production`, `development`, `other`). An event that has no
tier, such as every change to the graph, is left out by a tier filter. An unknown kind or tier is a
`400` naming the parameter, and a subscription's problem names it.

### Status for a consumer that missed events (FR5)

`GET /api/v1/work-items/status?uri=` answers the work item's state in each environment a deployment
of a family that has carried it reached: `live`, `regressed`, `never_deployed` or `unknown`, with the
deployment that decided it and the shas carrying it. It runs the same comparison along the whole
history, read from the graph rather than the log, which the archive trims. Per family the latest
successful deployment decides: `unknown` when its lineage is, `live` when it carries the work item,
`regressed` when an earlier one did, otherwise `never_deployed`. Where families disagree, `regressed`
wins over `live` (a work item one of whose services was rolled back is not wholly live), `live` over
`unknown`, and `unknown` over `never_deployed`. Environments are listed most critical tier first,
then by key.

## Where the issue was open or differed, and what was chosen

| #89 asked or left open | What was built | Why |
| --- | --- | --- |
| Derive in the Deployment upsert's transaction, or an ordered outbox | The change log as the outbox, drained by a scheduled round | A deployment spans several transactions; the log is already ordered and holds only what committed |
| `BUILT_FROM → Artifact → CONTAINS → …` | The registry's lineage edges, `DEPLOYED_TO` from the artifact | The edge #85 built; the traversal reads the edges declared in edges.yaml |
| "the previous succeeded deployment to the same Environment" | The previous one of the same artifact family there, with known lineage | Without the family, another service's deployment reads as a rollback; an unknown one says nothing to compare |
| Status `succeeded` | `SUCCESS`; `failed` is `FAILED` | The Deployment's status vocabulary |
| `occurredAt` on the event | `occurredAt` is when the event was logged, `deployedAt` when the deployment happened | `occurredAt` means log time on every other event |
| "the work items the failed artifact would have made live" | Those its new changes implement, against the deployment before | What "would have made live" means for every other comparison |
| `GET /api/v1/work-items/{uri}/status` | `GET /api/v1/work-items/status?uri=` | A URI holds `//`, which the firewall refuses in a path, as #85 found |
| `causedBy` as the write that completed the deployment | The last write of it the round had read | A round may read the log between two writes and find the graph already holding the second |
| Status where families disagree | `regressed` > `live` > `unknown` > `never_deployed` | Not specified; a partial rollback is the state a consumer must not miss |

## Consequences

- A consumer learns a work item is live, or no longer live, by following one kind of event, and can
  reconcile with one read after missing some.
- Derivation lags the deployment's last write by up to a round (a second by default), and a batch's
  events land after every event in it.
- Deduplication reaches back only as far as the log: an event the archive trimmed can be derived
  again if its deployment is written again after the trim.
- A change an artifact is said to CONTAIN after the deployment was derived does not re-derive it;
  the deployment's next write does. The status endpoint, read from the graph, reflects it at once.
- Derivation fell behind the archive's trim: it resumes at the oldest event the log keeps and logs
  `changefeed.derivation.skipped`; deployments only the skipped events touched have no events.
- A batch whose derivation keeps failing (a deployment the reads cannot handle) blocks the rounds
  after it, logged as `changefeed.dispatch.failed` with task `derive`, rather than being skipped.
- Two changes of one work item with the same sha in different repositories would share an event
  id; shas are unique enough in practice that this was accepted.
- Like the webhook dispatcher, derivation assumes one API instance: two would race on the position
  harmlessly (the compare-and-set drops the loser), but derive every batch twice.
