<!-- GENERATED FROM docs/adr/0025-agents-propose-facts-and-people-decide.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0025: Agents propose facts, and people decide them

## Status

Accepted. Implemented by [#74](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/74). Builds on
[ADR-0020](/adr/0020-one-authorisation-policy-evaluated-in-process) (the policy that decides who may
propose and who may decide), [ADR-0021](/adr/0021-mcp-server-and-persisted-queries-in-the-api) (the MCP
tool an agent proposes through) and
[ADR-0023](/adr/0023-the-change-feed-is-logged-in-the-write-transaction) (the feed a decision is logged
on). Generalises the link engine's review queue ([#28](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/28)).

## Context

An agent reading a repository finds facts the connectors cannot: that `payments` depends on
`shared-lib` because line 42 of `build.gradle.kts` says so, that a team owns a service because its
README says so. Until now an agent holding `graph:write` and a role that may write could state such a
fact directly, at full confidence, as if a person had checked it. That launders a guess into the
graph's word. The link engine (#28) already solved the same problem for its own inferences: a
candidate below the ownership threshold waits for a person. This decision gives every agent that
path, for any fact the ontology allows.

## Decision

### A proposal is a meta node holding any ontology-valid fact

`Proposal` is a meta type (ontology 1.13.0), keyed by a UUID and written only through
`/api/v1/proposals`; the generic node API refuses it, as it refuses the other meta types. It holds:

- the fact as JSON in `payload`: its type, properties, and for a relationship its two ends, and
  whether accepting it creates the fact or updates one the graph holds (`op`);
- `targetKey`, what the fact is about: a node's id, or a relationship's `TYPE:fromId>toId`, so two
  proposals of one fact meet on one key whoever made them;
- `status` (pending, accepted, rejected, superseded), the proposer (`proposedBy`, `proposedByKind`),
  `confidence`, `rationale`, `evidence`, `warnings`, and once decided `decidedAt`, `decidedBy` and a
  rejection's `reason`;
- provenance naming the proposer as an inference: `sourceSystem` `agent:<id>` (or `service:<id>`;
  a person's proposal is `manual`), `inferred` true, the proposer's confidence, and the proposal's own
  id as `sourceId`.

A proposal is validated exactly as the direct write of its fact would be - the same property rules,
derived identity, endpoint rules and exceptions, so the same 400 and 404 bodies - and beyond that may
not claim certainty (confidence 0 to 0.99), must bound its evidence (20 entries of 500 characters),
and may not propose the graph's own records (a meta type, or an edge that touches one). An end the
graph does not hold yet is a warning, not a refusal: the curator sees it, and accepting it fails
until the end exists.

### One fact, one pending proposal; a rejection is a tombstone

The queue never holds two pending proposals of one target key: the second is `409 proposal exists`
naming the first, from whichever proposer. A fact the graph already holds unchanged is `409 already
asserted`; one whose properties it would change is an `update` proposal. A rejection is kept, with
its reason, for `proposals.rejection-ttl` (90 days): the same fact proposed again inside it is `409
previously rejected` with the proposal and the curator's reason, so the agent learns why rather than
retrying. `?force=true` with an evidence set the rejection did not weigh reopens it: the new proposal
`SUPERSEDES` the rejection, which is marked superseded. Force never overrides a pending proposal.
The rule is pure (`ProposalRules.verdict`) and unit-tested apart from the store.

### Accepting writes the curator's word; deciding is logged and audited

Accepting writes the fact through the graph store as a manual write by the decider: `sourceSystem`
`manual`, confidence 1.0, `inferred` false, `writtenBy` the curator, and the proposal's id as
`sourceId`. A node is linked `PROPOSED_BY` to its proposal; a relationship cannot point at a node, so
it is traced by its `sourceId`. Properties the proposal does not name are kept. A proposal whose end
was deleted since is `409 cannot apply`, writes nothing and stays pending.

The decision is recorded only while the proposal is pending (a compare-and-set), and is logged on the
change feed as `proposal.accepted` or `proposal.rejected` in the same statement that records it, so
the event and the decision commit together. Making a proposal logs nothing: the feed's vocabulary
(ADR-0023) has no event for it, and adding one is a change to the feed, not to this queue. Each
decision is also an audit event (`FactStorePort`) naming the proposal, its target, its proposer and
the kind of subject that decided, and a `proposal.decided` log event.

### Who may propose and who may decide is the policy's

Two actions join the policy (revision `sdlc-authz-1.3.0`): `propose` (POST `/api/v1/proposals`) and
`review` (accept or reject), each needing `graph:write`. `curator`, `operator` and `admin` may do
both. `agent-curator` may read, query and propose, and no longer `link`: an agent with that role
states a fact only by proposing it. A new rule, `agents.review`, refuses an agent the review whatever
its roles and scopes, so no agent approves its own proposal or another's. A service with a reviewing
role may review, as a user may.

### The link engine's candidates are read and decided through the same queue

The queue reads the link engine's candidates as `CANDIDATE_LINK` proposals (`link-candidate:<id>`,
proposed by `service:link-engine`, a conflict shown as a pending proposal with a warning), and
accepting or rejecting one goes through the link engine, so its tombstones, conflicts and superseding
hold as before. They stay where the link engine keeps them.

### MCP: `propose_fact`, offered only to agent-curator

`propose_fact` stands for `POST /api/v1/proposals` (with `force` as the query parameter) and answers
`{proposalId, status}`. A 409 - a pending proposal or a tombstone - is a tool error whose text starts
`duplicate:`, so an agent stops rather than proposing again. A tool may now name a role it needs
(`requiresRole` in the manifest); the MCP endpoint serves each caller a server whose tool list holds
only the tools its roles open, so an agent without `agent-curator` is neither offered nor able to
call `propose_fact`.

### Observability

`sdlc_proposals_total{kind, proposed_by_kind, outcome}` counts proposals made and decided;
`sdlc_proposals_pending` and `sdlc_proposals_stale` (pending longer than `proposals.stale-after`, 14
days) are counted every `proposals.count-interval`.

## Defaults chosen where the issue left a choice

| Question | Default | Why |
| --- | --- | --- |
| Rejection TTL | 90 days (`proposals.rejection-ttl`) | Long enough that an agent re-reading the same file weekly does not re-propose; short enough that a changed codebase is looked at again. |
| Reopening a rejection | `force=true` and an evidence set that differs | The curator's reason was about the evidence they saw; new evidence is what deserves another look. |
| Auto-accept | Off; `enabled`, `min-confidence` 0.98 and a named `allowed-subjects` list all needed | No agent is trusted by omission. An auto-accepted fact keeps the agent's inferred provenance and confidence, so landing without a person never launders a guess. |
| Unroled tokens | Unchanged | The default policy judges an unroled token by its scopes alone, as before (ADR-0020); an unroled agent with `graph:write` may still write directly. Agents are steered to proposals by their role, not a blanket rule on their kind. |
| Edge proposals and `PROPOSED_BY` | A node only | An edge cannot point at a node; its provenance's `sourceId` names the proposal. |
| An end missing when proposed | A warning | The agent may be proposing both ends; the curator decides once they exist. |

## Deviations from the issue

- **Edge versioning.** The issue asks that accepting an update close the previous fact (`validTo`).
  Nodes are versioned by the store (#33); relationships are not, and an accepted relationship's
  provenance replaces the previous one's. Versioning relationships is a change to the store for every
  writer, not to this queue.
- **Fact and decision are two transactions.** The fact is written through the graph store (its
  validation, versioning and change event), then the decision is recorded. A failure between them
  leaves the fact written and the proposal pending; accepting it again writes the same fact again and
  records the decision, so the retry is safe.
- **One review screen, two routes.** `/review/proposals` lists every proposal and filters to the link
  engine's with type `CANDIDATE_LINK`; `/links/candidates` stays, because it also runs a resolution
  and filters candidates by provider and confidence. Retiring it is left for when the queue grows
  those controls.
- **An unfiltered queue holds Proposal nodes only.** The link engine's candidates are listed when the
  type filter asks for them, because the two are paged by different stores.
- **A candidate's rejection reason** is answered but not kept: the link engine's rejection has no
  reason field.
- **Two concurrent proposals of one fact** may both be queued: the check is a read before the create,
  not a uniqueness constraint. A curator then sees the fact twice, and accepting one and rejecting
  the other leaves the fact written and a tombstone against it.

## Consequences

- An agent holding `agent-curator` can no longer state a relationship directly (`link`); an existing
  deployment that relied on it moves to `propose_fact`, or gives the agent a person's role.
- The ontology gains a meta type and two relationships, a minor version; the policy a revision.
- The review queue is a list a person must work through. The stale gauge says when it is not.
