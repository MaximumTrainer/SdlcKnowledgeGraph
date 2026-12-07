<!-- GENERATED FROM docs/adr/0026-agents-record-what-they-did-in-a-decision-ledger.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0026: Agents record what they did in a decision ledger

## Status

Accepted. Implemented by [#78](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/78). Builds on
[ADR-0020](/adr/0020-one-authorisation-policy-evaluated-in-process) (the policy that decides who may
record), [ADR-0021](/adr/0021-mcp-server-and-persisted-queries-in-the-api) (the MCP tools and the agent
query API that capture what a run consulted), [ADR-0022](/adr/0022-context-packs-are-rendered-to-a-budget-by-rules)
(whose `[nN]` citations a run now records) and
[ADR-0025](/adr/0025-agents-propose-facts-and-people-decide) (a proposal can be a decision's outcome).

## Context

The agent query API audits what an agent asked (#31), and the evaluation harness (#32) scores the
curated queries against golden questions. Neither records what an agent did with an answer: the pull
request it opened, the deployment it promoted, the change it declined because the blast radius was
too large, and which facts it relied on. Without that, "what have agents done to this repository",
"was the graph's answer right, judged by what happened next" and "has another agent already tried
this" have no answer.

## Decision

### A run and its decisions are meta nodes, written by their own store

`AgentRun` and `Decision` are meta types (ontology 1.14.0), keyed by UUID and written only through
`/api/v1/agent-runs`. A run holds who started it (`agentId`, `agentKind`, `actorId`, `onBehalfOf`),
its `goal`, `host`, `externalRef`, `status` (running, succeeded, failed, abandoned), when it started
and finished, how many queries and decisions it made, and what it consulted. A decision holds its
`kind` (act, abstain, propose, escalate), `action`, `target`, a bounded `rationale`, the agent's
`riskAssessment`, `decidedAt`, its correlation id `decisionRef`, and the relationships it cited as
`citedEdges` JSON, since an edge has no id to point at.

- `HAS_DECISION` joins a run to each decision made in it, `ACTED_ON` a decision to its target and
  `CITES` a decision to each fact it relied on, stamped with `query`, `confidenceSeen`,
  `observedAtSeen` and `validToSeen`.
- `OUTCOME_OF` joins a Deployment, PullRequest, Incident or Proposal to the decision it names, with
  `outcomeKind` and `observedAt`.
- The ledger keeps structured decisions and a rationale the agent chose to give, never prompts or
  model output.

### Only an agent or a service records, and only in its own run

Writing to the ledger is a new action, `record`, on `graph:read`: the ledger is attribution, not a
change to the facts, so a key that may only read may record. `record` is granted to every role the
policy knows through `attribution_actions`, so no existing role's grants change. A rule,
`agents.ledger`, refuses `record` to anything but an agent or a service: a person is not an agent run.
The revision that added both is `sdlc-authz-1.4.0`.

A run belongs to the key that started it. Only the same key records decisions in it, adds to what it
consulted or finishes it (`403 not your run`), and only while it runs (`409 run finished`). A run
left open past `sdlc.agents.run-timeout` (6 hours) is marked abandoned by a job that runs every
`sdlc.agents.abandon-interval` (5 minutes).

### A citation is stamped with what the graph said when the decision was made

A decision's target and every cited node must be in the graph (`404 nodes not found` naming each).
Each citation is stamped with the cited node's provenance as it stands: `observedAtSeen` is its
observation time (its ingestion time when it has none), `validToSeen` its end of validity, and
`confidenceSeen` its confidence, seen through the surest relationship joining it to the target when
there is one, as a blast radius reaches it. So citing `shared-lib` for a decision on `payments` that
depends on it at 0.95 stamps 0.95, the confidence the agent was shown, not shared-lib's own 1.0.

### What a run consulted is captured where the agent reads

A request carrying `X-Sdlc-Run-Id` is inside that run. The run must be the caller's own and open,
or the request is refused before anything is read. Then:

- on `/graphql/agent`, every node id the answer names is recorded as consulted, with the persisted
  query's name;
- on `/mcp`, the header is read from the session's request, and every node a read tool's answer
  cites is recorded, with the tool's name; the run tools take `runId` too, so a host that cannot set
  a header still records;
- on `POST /api/v1/context-pack`, the node ids behind the pack's `[nN]` citations are recorded
  (closing ADR-0022's deferral).

A run keeps the `sdlc.agents.max-consulted` (500) most recent node ids, each once, with the query
that last answered it, as JSON on the run, updated with a compare-and-set on its query count so two
queries landing together both count. `cites: "auto"` copies what the run consulted that the graph
still holds, up to `sdlc.agents.max-cites` (500). Recording never fails the read: a failure is
logged as `agent.consulted.failed`.

### An outcome names its decision; the writer links it

A decision's answer carries its `decisionRef` and the trailer `Sdlc-Decision: <ref>` to paste into
the commit message or pull request body it leads to. A node that names a decision is linked to it:

- a deployment report's `decisionRef`, or an `Sdlc-Decision:` line in its `commitMessage`, becomes
  the Deployment's `decisionRef`;
- ServiceNow's `u_sdlc_decision` field becomes the Incident's;
- a PullRequest, or any outcome type, written through the node API with `decisionRef`;
- a proposal made with `decisionRef`, when it is accepted or rejected.

The writer offers each node it writes to the outcome linker, which maps the node's type and its own
status to an outcome kind (`deployment.succeeded`, `deployment.failed`, `pr.opened`, `pr.merged`,
`pr.closed`, `incident.opened`, `proposal.accepted`, `proposal.rejected`) and merges `OUTCOME_OF`. A
ref no decision holds is counted in `sdlc_agent_outcomes_unmatched_total` and otherwise ignored:
the writer's fact is written whatever the ledger makes of it.

### The reads

- `GET /api/v1/graph/agent-activity?nodeId=&depth=0..1&since=&limit=`: the decisions that acted on
  or cited a node, or whose outcome it is, and at depth 1 those about its neighbours, newest first,
  each with its run, how many facts it cited and its outcomes. A citation of a type the reader may
  not see is left out and counted in `truncatedByPolicy`.
- `GET /api/v1/agent-runs?agentId=&status=&since=&cursor=&limit=` and `GET /api/v1/agent-runs/{id}`.
- `GET /api/v1/graph/why-failed` gains `precedingDecisions`: the decisions that acted on the
  deployment's repository or artifact after its last success and up to it, and those whose outcome it
  is, newest first, at most 50.

The node page gains an Agent activity panel, and `/admin/agents` lists the runs.

### Defaults where the issue left a choice

| #78 asked | What was built | Why |
| --- | --- | --- |
| A `CITES_EDGE` record | `citedEdges` JSON on the Decision | The issue's FR1 settles it: an edge has no id to point at |
| `GET .../deployments/{id}/why-failed` | `precedingDecisions` on the existing `/graph/why-failed` | The endpoint #21 shipped; GraphQL's `whyDeploymentFailed` is unchanged |
| `confidenceSeen` from the node's provenance | The lower of the node's own and the surest relationship to the target | What the agent was shown; the acceptance criterion expects the edge's 0.95 |
| The acceptance capture through `whoOwns` | Through `nodeNeighbourhood` | `whoOwns` reads fields the policy cannot filter, which an `agent-reader` may not run |
| `record_decision` sets the run on the MCP client | `runId` argument, or `X-Sdlc-Run-Id` on the session | The MCP server is stateless; the host sets the header or the agent names the run |
| `sdlc_agent_decisions_total{agent, kind, action}` | Without `action` | `action` is free text, an unbounded label |
| GitHub reads the trailer from PRs (#36) | The node API and the deployment report's `commitMessage` | No pull request connector exists yet; one that writes `decisionRef` is linked unchanged |
| Incident connectors read `decisionRef` | ServiceNow's `u_sdlc_decision` field | The one incident connector there is |
| `onBehalfOf` from delegation (#77) | Read from the principal's `onBehalfOf` attribute when set | Delegation is #77's |

### Deferred

- Replay evaluation (FR7) and the `suspect` flag: #32's runner does not exist yet. The citations
  carry the query and what was seen, which is what a replay needs.
- Retention (FR8): runs and decisions are not archived by `lifecycle.archive`, and not versioned.
- Ledger writes are not logged on the change feed.

## Consequences

- "What have agents done to this repository" is one read, on the node's page and over the API.
- An outcome is evidence about a decision, and a decision's citations say what the graph told the
  agent then, so "was the answer right" can be asked of real decisions once replay exists.
- An agent that does not paste the trailer, or a pipeline that drops the field, leaves its outcome
  unlinked; the unmatched counter shows refs that point nowhere, not refs that were never sent.
- Any agent or service key may write to the ledger, so a misbehaving agent can fill it; it cannot
  write to another key's run, and cannot write a fact.
