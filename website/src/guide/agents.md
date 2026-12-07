<!-- GENERATED FROM docs/AGENTS.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# Agents: the MCP server and the agent query API

An AI agent can ask the graph two ways, both decided by the same policy as every other request
([Governance](/guide/governance)):

- **The MCP server** at `/mcp`: tools an MCP client (Claude, VS Code, Cursor, an agent framework)
  discovers and calls. The tools are generated from the ontology, so a new type or property reaches
  every agent with no tool written by hand ([#97](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/97)).
- **The agent query API** at `POST /graphql/agent`: a fixed set of persisted GraphQL queries,
  addressed by the hash of their text ([#31](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/31)).

Why they are built this way, and what the issues asked for that was not built, is
[ADR-0021](/adr/0021-mcp-server-and-persisted-queries-in-the-api).

## Connecting an MCP client to the dogfood

The dogfood instance ([Dogfood instance](/guide/dogfood)) serves its MCP server at:

```text
https://sdlc-graph.fly.dev/mcp
```

It speaks MCP's **streamable HTTP** transport, stateless. It needs no token, because the dogfood
runs the anonymous read-only mode ([Authentication](/guide/auth#without-an-identity-provider-the-anonymous-read-only-mode)).
Every read tool answers. Every write tool answers `forbidden: {"error":"this instance is read-only"}`.

**Claude Code:**

```bash
claude mcp add --transport http sdlc-graph https://sdlc-graph.fly.dev/mcp
```

**VS Code** (`.vscode/mcp.json`):

```json
{
  "servers": {
    "sdlc-graph": { "type": "http", "url": "https://sdlc-graph.fly.dev/mcp" }
  }
}
```

**Cursor** (`.cursor/mcp.json`) and other clients that take a URL:

```json
{
  "mcpServers": {
    "sdlc-graph": { "url": "https://sdlc-graph.fly.dev/mcp" }
  }
}
```

**A client that speaks only stdio**, such as Claude Desktop's `claude_desktop_config.json`, bridges
with [`mcp-remote`](https://www.npmjs.com/package/mcp-remote), which needs Node.js:

```json
{
  "mcpServers": {
    "sdlc-graph": { "command": "npx", "args": ["-y", "mcp-remote", "https://sdlc-graph.fly.dev/mcp"] }
  }
}
```

**To look before connecting**, list the tools with `curl`. Streamable HTTP asks the client to accept
both content types:

```bash
curl -s https://sdlc-graph.fly.dev/mcp \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc": "2.0", "id": 1, "method": "tools/list"}' | jq '.result.tools[].name'
```

The MCP Inspector (`npx @modelcontextprotocol/inspector`) connects to the same URL with the
*Streamable HTTP* transport.

Then ask the agent something the graph knows, for example "who owns the SdlcKnowledgeGraph
repository, and what would a change to it reach?" It should call `describe_ontology`, then
`resolve_node` or `find_node`, then `who_owns` and `blast_radius`, and cite the ids it used.

## Connecting to an instance that signs people in

On an instance with an identity provider ([Authentication](/guide/auth)), every call carries a bearer token,
and the tools answer exactly what the REST API answers that token.

- **A person** sends their own token, for example with Claude Code's
  `--header "Authorization: Bearer $TOKEN"`. The person's scopes and roles decide each call.
- **An agent** is a client of the identity provider, registered as a service principal of kind
  `agent` ([Authentication](/guide/auth#registering-one)). It gets a client-credentials token and sends it the
  same way. The policy judges it as a user with the same roles and scopes, and never lets it
  administer the graph ([Governance](/guide/governance#agents)). Until it is registered, every call
  is refused with `403 {"error": "unregistered service principal"}`.

```bash
TOKEN=$(curl -s http://localhost:8081/realms/sdlc/protocol/openid-connect/token \
  -d grant_type=client_credentials -d client_id=triage-agent -d client_secret=... | jq -r .access_token)
claude mcp add --transport http sdlc-graph http://localhost:5173/mcp --header "Authorization: Bearer $TOKEN"
```

The web interface's nginx proxies `/mcp` and `/graphql/agent` to the API, and no other GraphQL path.
Run from source, the API answers on `http://localhost:8080/mcp` too.

## The tools

| Tool | What it answers | The request it stands for |
| --- | --- | --- |
| `describe_ontology` | The node types, edge types, sources and templates, and the persisted queries. Call it first. | `GET /api/v1/ontology`, `GET /api/v1/agent/queries` |
| `find_node` | Nodes whose name or key holds the text, nearest match first | `GET /api/v1/search` |
| `resolve_node` | The node an identifier names: `Type:key`, a git remote, an ARN, a ServiceNow sys_id or number, or a bare key | `GET /api/v1/resolve` |
| `get_node` | One node, with its provenance, optionally as of an instant | `GET /api/v1/nodes/{type}/by-key` |
| `list_edges` | A node's relationships | `GET /api/v1/edges` |
| `traverse` | A node's neighbourhood, up to three hops | `GET /api/v1/graph/neighbourhood` |
| `blast_radius` | What a change to a node reaches, with paths and confidences | `GET /api/v1/graph/impact` |
| `who_owns` | The teams that own a node, and the path that says so | `GET /api/v1/graph/owners` |
| `why_deploy_failed` | A failed deployment's lineage and what changed since the last success | `GET /api/v1/graph/why-failed` |
| `context_pack` | The facts around one or more nodes, ranked, cut to a token budget and written as cited Markdown for a prompt ([#79](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/79), [#96](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/96)); see [Context packs](#context-packs) | `POST /api/v1/context-pack` |
| `watch_changes` | The graph's changes after a cursor, in order, and the cursor to ask from next ([#76](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/76)); see [Following changes](#following-changes) | `GET /api/v1/changes` |
| `evaluate_policy` | Whether the agent-actions policy allows an action, such as rollback, on the facts given | `POST /api/v1/policy/evaluate` |
| `propose_fact` | Puts a node or relationship you found in front of a person, with how sure you are, why and where you found it; offered only to `agent-curator` ([#74](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/74)); see [Proposing a fact](#proposing-a-fact) | `POST /api/v1/proposals` |
| `start_run`, `record_decision`, `finish_run` | Open a run, record what you did in it with the facts you relied on, and close it; any agent may call them ([#78](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/78)); see [Recording what you did](#recording-what-you-did) | `POST /api/v1/agent-runs`, `.../{id}/decisions`, `.../{id}/finish` |
| `upsert_<Type>` | Creates a node of the type, or replaces the properties of the one at its key | `POST /api/v1/nodes/{type}`, then `PUT .../by-key` on 409 |

There is one `upsert_<Type>` for every type a person may write. Its `props` schema is the type's
properties from the registry, with their types, enums, examples and required flags. The read
tools' enums are the registry's node types, edge types and templates.

`./gradlew generateOntology` writes the tools to `backend/src/main/resources/mcp/tools.json`.
`ontologyDriftCheck` fails the build while that file is stale, and the API refuses to start on a
manifest that does not match the registry it loaded.

### What a result looks like

A result is the API's answer and the facts to cite, as `structuredContent` and as JSON text:

```json
{
  "result": {"id": "Team:platform-team", "type": "Team", "key": "platform-team", "props": {...}, "provenance": {...}},
  "citations": [
    {"id": "Team:platform-team", "source": "github", "observedAt": "2026-09-01T00:00:00Z", "confidence": 1.0, "inferred": false, "stale": false}
  ]
}
```

Every node and edge the answer names is cited once, with its source, when it was observed, its
confidence, whether a rule inferred it, and whether it is stale. A node reached along a path is cited
with the path's confidence.

### What a refusal looks like

A refusal is a tool error (`isError: true`) whose text is its kind, then the API's own body:

```text
forbidden: {"error":"policy denied","policy":"roles","reason":"the role viewer may not create Team"}
invalid: {"errors":[{"field":"defaultBranch","message":"defaultBranch is required"}]}
rate_limited: {"error":"rate_limited","retryAfterSeconds":2}
```

The kinds are `invalid`, `unauthenticated`, `forbidden`, `not_found`, `conflict`, `rate_limited`,
`unavailable` and `error`. A tool called without an argument it needs is refused before anything is
sent: `invalid: nodeId is required`.

## Context packs

A context pack is the graph around one or more nodes, cut to the room a prompt has and written for a
model to read ([#79](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/79), [ADR-0022](/adr/0022-context-packs-are-rendered-to-a-budget-by-rules)).
Every fact in it has an id to quote, and the same question on the same graph gives the same bytes.

**When to use one.** Use a pack when the next step is a prompt: you want what matters around a
repository, a service or an incident, and you have a token budget. Use a query or `traverse` when a
program reads the answer, or when you need everything rather than the most relevant part.

### Asking for one

Over MCP, call `context_pack`:

```json
{"anchors": ["github.com/acme/payments"], "budget": {"maxTokens": 1500}, "includeImpact": true}
```

Over REST, `POST /api/v1/context-pack` takes the same body. `format` defaults to `markdown` over MCP
and to `json` over REST, which is the answer #96 gave.

| Field | What it does | Default |
| --- | --- | --- |
| `anchors` | 1 to 10 node ids, or any identifier `resolve_node` reads | |
| `startId`, `template` | Instead of anchors: #96's template walk from one node | |
| `depth` | Hops from each anchor, 1 to 3 | 2 |
| `direction` | `both`, `out` or `in` | `both` |
| `edgeTypes`, `nodeTypes` | Only walk these edges, only reach these types | all but the registry's own |
| `minConfidence` | Leave out a node whose best path is less sure | 0.5 (0 for a template) |
| `budget` | `{maxTokens, maxBytes, maxNodes}`, at least one; or a bare number of nodes | 2 000 tokens over MCP |
| `format` | `markdown`, `jsonld` or `json` | see above |
| `include` | `provenance` (true), `properties` (`identity`, `summary` or `all`; `summary`), `retired` (false), `stubs` (false) | |
| `includeImpact` | Also take in what a change to each anchor reaches; not with `asOf` | false |
| `asOf` | Read the graph as it was then | now |

An anchor the graph does not hold is `404 {"error": "node not found", "missing": [...]}`. One you may
not see is `403 policy denied`, as a read of it is.

### How a pack is chosen

The candidates are every node within `depth` of an anchor. The policy removes what you may not see
before anything else happens, so a hidden node uses none of the budget and is never named. Each
remaining node is scored:

```text
score = 0.4 · 1/(1 + distance) + 0.3 · confidence + 0.1 · recency + 0.2 · typeWeight[type]
recency = max(0, 1 − days since the source last saw it / 365)
```

`distance` and `confidence` are those of the node's best path from an anchor. The type weights are
Team and Service 1.0, Repository 0.9, CloudResource 0.8, Deployment and Environment 0.6, Pipeline and
ConfigurationItem 0.5, Artifact 0.4, and 0.3 for any other type. Anchors come first. A tie is broken
by type, then key. The weights are `contextpack.weights` and `contextpack.type-weights`.

### What the budget means

`maxTokens` and `maxBytes` are measured on the pack as written, header and all. `maxNodes` counts the
nodes beside the anchors. Nodes are taken in score order. A node that does not fit is skipped, and a
smaller one after it may still fit. **A pack is never over its budget.**

Tokens are estimated, not counted. The estimate is a line's characters over three, plus two for a
heading. It is within 15 % of cl100k_base on the golden packs; `contextpack.tokenizer=cl100k` counts
exactly when JTokkit is on the classpath. Leave your model some headroom. The most a pack may ask
for is `contextpack.max-tokens` (8 000) or `contextpack.max-bytes` (64 KiB).

### Reading and citing one

```text
# Context pack (1 anchor, depth 2, asOf current, 594/2 000 tokens)
## [n1] Repository github.com/acme/payments  (anchor)
- host: github.com · org: acme · name: payments · defaultBranch: main
- prov: github conf=1.00 seen=2026-09-01
- [e1] OWNED_BY{pathPatterns=[*]} → [n3] Team payments-team  (conf=1.00, src=github)
- [e2] DEPENDS_ON{kind=library, manifest=build.gradle.kts, version=^3.5.0} → [n4] Repository github.com/acme/shared-lib  (conf=0.95, inferred, src=github)
## [n2] Service payments-api
...
## Not included
- 1 node below confidence 0.5
```

- `[nN]` is a node and `[eN]` a fact about two of them. Quote them when you rely on a fact.
- The manifest maps each id to the graph's own: `n3` to `Team:payments-team`, `e1` to
  `OWNED_BY:Repository:github.com/acme/payments>Team:payments-team`. Over MCP it is the second text
  block, and its citations are the result's `citations`. Over REST it is in the
  `X-Sdlc-Context-Manifest` header (base64 JSON), and inline in a `json` or `jsonld` body. For
  `json` and `jsonld` the header leaves the citations to the body; a Markdown header drops them
  past 32 KiB and says `citationsOmitted: true`, so ask for `json` to read them.
- `inferred` marks a fact a rule proposed rather than a source stated. `conf` is how sure the graph
  is.
- `## Not included` says what was left out, and why: below confidence, removed by policy, or over
  budget, naming the best node that did not fit.
- The ids are the pack's own. They do not carry over to another pack.

A worked prompt:

```text
You are reviewing a change to github.com/acme/payments. Use only the facts in the context pack
below, and cite each fact you use by its id, such as [n3] or [e2]. If the pack does not say, say
that you do not know.

<context pack from context_pack, as returned>

Question: who should review a change to the shared library this repository depends on?
```

An answer such as "platform [n6] owns shared-lib [n4] ([e5]), which payments depends on ([e2],
inferred, conf 0.95)" can be checked fact by fact against the manifest.

`format: jsonld` writes the same pack as JSON-LD for a tool that reads linked data. Its `@context` is
the ontology's, cut to the terms the pack uses. The whole context is at
`GET /api/v1/ontology/context.jsonld`.

| Setting | Environment | Default |
| --- | --- | --- |
| `contextpack.max-tokens` | `CONTEXTPACK_MAX_TOKENS` | `8000` |
| `contextpack.max-bytes` | `CONTEXTPACK_MAX_BYTES` | `65536` |
| `contextpack.candidate-limit` | `CONTEXTPACK_CANDIDATE_LIMIT` | `5000` |
| `contextpack.tokenizer` | `CONTEXTPACK_TOKENIZER` | `heuristic` (or `cl100k`) |

## Following changes

An agent that acts on the graph over time, rather than once, can ask what has changed instead of
reading everything again. `watch_changes` answers a page of the change log
([ADR-0023](/adr/0023-the-change-feed-is-logged-in-the-write-transaction)): each change after a
cursor, in order, with what changed and how, the names of the properties that changed (never their
values) and who changed it, and `nextCursor`. It sees only what the agent may read.

The loop is to keep one number:

1. Call `watch_changes` with no cursor (or with `types` and `keyPrefix` to narrow it). Keep
   `nextCursor`.
2. Act on the changes that matter, reading a node with `get_node` when its new values are needed.
3. Call again with `cursor` set to the kept `nextCursor`, and keep the new one. An empty page still
   moves the cursor on.
4. If the call fails with `cursor_expired: resync from N`, the log no longer holds what the agent
   missed: read what it needs afresh, then carry on from the `latestSequence` of a fresh call with
   no cursor.

`watch_changes` is a poll. A program that wants changes pushed can follow
`GET /api/v1/changes/stream` as Server-Sent Events, which takes the same token and filters
([Adapters](/guide/adapters#outbound-the-change-feed)). An agent may not create webhook
subscriptions.

## Proposing a fact

What an agent infers - a dependency read from a build file, an owner read from a README - is a
proposal, not a fact, until a person accepts it
([ADR-0025](/adr/0025-agents-propose-facts-and-people-decide)). An agent holding `agent-curator`
may not write the graph directly; it calls `propose_fact`:

```json
{
  "kind": "edge",
  "payload": {
    "type": "DEPENDS_ON",
    "fromId": "Repository:github.com/acme/payments",
    "toId": "Repository:github.com/acme/shared-lib",
    "props": { "kind": "library", "manifest": "build.gradle.kts" }
  },
  "confidence": 0.9,
  "rationale": "declared in build.gradle.kts line 42",
  "evidence": ["build.gradle.kts:42"]
}
```

It is validated as the direct write would be, and refused in the same words: an edge the ontology
does not allow, a missing required property. `confidence` is below 1: certainty is a person's word.
The answer is `{proposalId, status}`, `pending` until a curator decides on the review page
(`/review/proposals`).

When to propose, and when to stop:

- Propose what you found and can point at. Put the file and line, or the link, in `evidence`: the
  curator checks it.
- An error starting `duplicate:` means the fact is already waiting (`proposal exists`) or a curator
  rejected it (`previously rejected`, with their reason). Stop. Proposing it again changes nothing
  for 90 days.
- If you have evidence the rejection did not weigh, propose again with `force: true` and that
  evidence. It reopens the rejection; the same evidence does not.
- `already asserted` means the graph holds the fact as you would state it. Nothing to do.

## Recording what you did

The ledger records what an agent did with what the graph told it
([ADR-0026](/adr/0026-agents-record-what-they-did-in-a-decision-ledger)): the pull request it
opened, the deployment it promoted, the change it declined, and the facts it relied on. It records
attribution, not permission: any agent or service key may record, an `agent-reader` included, and a
person may not.

1. Call `start_run` with a one-sentence `goal` before you act, and keep the `runId` it answers.
   Have your host send it as `X-Sdlc-Run-Id` on the MCP session if it can: every node your read
   tools answer is then recorded as consulted by the run. The same header on `/graphql/agent` and
   `POST /api/v1/context-pack` does the same.
2. Call `record_decision` for each thing you do, or deliberately do not do:

   ```json
   {
     "runId": "7d2c1f0e-1b2a-4c3d-8e9f-0a1b2c3d4e5f",
     "kind": "act",
     "action": "open-pr",
     "target": "Repository:github.com/acme/payments",
     "rationale": "1 dependent, confidence 0.95",
     "cites": "auto",
     "riskAssessment": { "blastRadiusNodes": 1, "maxConfidence": 0.95, "minConfidence": 0.95 }
   }
   ```

   `kind` is `act`, `abstain` (you chose not to), `propose` (you proposed a fact instead) or
   `escalate` (you handed it to a person). `cites` is the facts you relied on,
   `[{"nodeId": "...", "query": "blast_radius"}]`, or `"auto"` for everything the run consulted.
   Each citation is stamped with the confidence and observation time the graph gave it then. Keep
   the rationale to a sentence or two of why; never put a prompt, model output or a secret in it.
3. Paste the `trailer` the answer gives, `Sdlc-Decision: <decisionRef>`, on its own line at the end
   of the commit message or pull request body the decision leads to, or send `decisionRef` in the
   deployment report. When the deployment, pull request, incident or proposal arrives naming it, it
   is linked to your decision as its outcome.
4. Call `finish_run` with `succeeded`, `failed` or `abandoned`, once. A run left open for
   `sdlc.agents.run-timeout` (6 hours) is marked abandoned.

`not_found:` on `record_decision` names every target or citation the graph does not hold.
`forbidden:` with `not your run` means the run was started by another key; `conflict:` with
`run finished` that it is closed: start a new one.

The decisions about a node are on its page and at
`GET /api/v1/graph/agent-activity?nodeId=<id>`: read them before you act, to see whether another
agent has already tried.

## The agent query API

`GET /api/v1/agent/queries` lists the persisted queries, with the id to send, what each answers and
its variables. The documents are under `backend/src/main/resources/graphql/persisted/`:

| Query | Variables | Answers |
| --- | --- | --- |
| `findNode` | `id`, `asOf` | A node and its provenance |
| `nodeNeighbourhood` | `id`, `direction`, `edgeType`, `asOf` | A node's relationships, one hop |
| `blastRadius` | `nodeId`, `depth`, `minConfidence`, `direction` | What a change reaches |
| `whoOwns` | `nodeId` | The owners, the path and its confidence |
| `whyDeployFailed` | `deploymentId` | A failed deployment's lineage and reasons |
| `recentDeployments` | `repoKey` | A repository's deployments |
| `openIncidentsForRepo` | `repoId` | The incidents recorded against a repository, with their state |

Send one by its hash or its name, or in the Apollo APQ form:

```bash
curl -s https://sdlc-graph.fly.dev/graphql/agent -H 'Content-Type: application/json' \
  -d '{"id": "findNode", "variables": {"id": "Repository:github.com/maximumtrainer/sdlcknowledgegraph"}}'
curl -s https://sdlc-graph.fly.dev/graphql/agent -H 'Content-Type: application/json' \
  -d '{"extensions": {"persistedQuery": {"version": 1, "sha256Hash": "<id>"}}, "variables": {...}}'
```

The answer is GraphQL's own, with `extensions.meta`:

```json
{
  "persistedQueryId": "6f86b1c2...",
  "persistedQueryName": "blastRadius",
  "policyRevision": "sdlc-authz-1.2.0",
  "freshness": {"github": 90, "servicenow": null},
  "truncatedByPolicy": 0,
  "truncatedByLimit": 0
}
```

`freshness` is each source's lag in seconds, or null if it has never synced. `truncatedByPolicy` is
how many nodes the policy withheld. `truncatedByLimit` is how many list items were cut to
`sdlc.agents.max-results`.

| Refusal | When |
| --- | --- |
| `400 {"error": "persisted_query_required"}` | The body carries a query rather than an id |
| `404 {"error": "persisted_query_not_found"}` | No persisted query has that id or name |
| `400 {"error": "max_depth_exceeded"}`, `max_complexity_exceeded` | The query reaches deeper, or selects more fields, than the limit |
| `429 {"error": "rate_limited"}` with `Retry-After` | The caller is over its rate |
| `403 {"error": "policy denied", "policy": "agents.api"}` | The caller is a person: people use `/graphql` |

To add a query, put `<name>.graphql` under `graphql/persisted/`, holding one query named `<name>`
with a leading `#` comment that says what it answers. Then run
`./gradlew generatePersistedQueryManifest` and commit both. `persistedQueryManifestCheck`, part of
`check`, fails while the manifest is stale, and a test validates every query against the schema.

## How well the answers are scored

The persisted queries are scored against golden questions on every pull request
([ADR-0027](/adr/0027-answer-quality-is-scored-against-golden-questions),
[Testing](/guide/testing#answer-quality)): precision, recall and F1 over the nodes an answer returns,
the same over its relationships, and recall weighted by the confidence the answer gave. The latest
published report is `GET /api/v1/eval/latest`, and **Eval** in the web interface (`/admin/eval`);
`sdlc_eval_score{type, metric}` carries its scores to Prometheus. A score is a measure of these
questions over these fixtures, not of every question: trust an answer's own `confidence` and
provenance over the report.

## The guarantees

- **One decision path.** Every tool call is the REST request in the table above, made over loopback
  with the caller's own token. The scopes, roles, ownership, sensitivity, redaction, read-only guard
  and service principal registry decide it exactly as they decide that request. A persisted query
  is decided as a `/graphql` query, with `api: agent` in the policy's context.
- **The anonymous reader** of a read-only instance gets every read tool and every persisted query,
  as it gets every REST read.
- **Rate limits.** Each caller has a bucket shared by both surfaces: `sdlc.agents.rate-limit`, 120
  requests a minute with a burst of 30. The anonymous reader is limited by its address. A context
  pack asked for over REST by an agent or the anonymous reader has a bucket of its own, of the same
  size.
- **Bounds.** A persisted query may reach `sdlc.agents.max-depth` (8) deep, select
  `sdlc.agents.max-complexity` (500) fields, and answer lists of `sdlc.agents.max-results` (200).
- **An audit.** Every question is logged as `agent.query` and counted in
  `sdlc_agent_queries_total{surface, name, kind, outcome}` ([Observability](/guide/observability)).
  The variables and arguments are never logged.

| Setting | Environment | Default |
| --- | --- | --- |
| `sdlc.agents.mcp-enabled` | `SDLC_MCP_ENABLED` | `true` |
| `sdlc.agents.max-depth` | `SDLC_AGENT_MAX_DEPTH` | `8` |
| `sdlc.agents.max-complexity` | `SDLC_AGENT_MAX_COMPLEXITY` | `500` |
| `sdlc.agents.max-results` | `SDLC_AGENT_MAX_RESULTS` | `200` |
| `sdlc.agents.rate-limit.requests-per-minute` | `SDLC_AGENT_RATE_LIMIT_RPM` | `120` |
| `sdlc.agents.rate-limit.burst` | `SDLC_AGENT_RATE_LIMIT_BURST` | `30` |
| `sdlc.agents.run-timeout` | `SDLC_AGENT_RUN_TIMEOUT` | `PT6H` |
| `sdlc.agents.abandon-interval` | `SDLC_AGENT_ABANDON_INTERVAL` | `PT5M` |
| `sdlc.agents.max-consulted` | `SDLC_AGENT_MAX_CONSULTED` | `500` |
| `sdlc.agents.max-cites` | `SDLC_AGENT_MAX_CITES` | `500` |
