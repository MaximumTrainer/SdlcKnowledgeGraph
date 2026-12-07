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
| `context_pack` | A ranked, budgeted subgraph shaped by a template ([#96](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/96)) | `POST /api/v1/context-pack` |
| `evaluate_policy` | Whether the agent-actions policy allows an action, such as rollback, on the facts given | `POST /api/v1/policy/evaluate` |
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
  "policyRevision": "sdlc-authz-1.1.0",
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

## The guarantees

- **One decision path.** Every tool call is the REST request in the table above, made over loopback
  with the caller's own token. The scopes, roles, ownership, sensitivity, redaction, read-only guard
  and service principal registry decide it exactly as they decide that request. A persisted query
  is decided as a `/graphql` query, with `api: agent` in the policy's context.
- **The anonymous reader** of a read-only instance gets every read tool and every persisted query,
  as it gets every REST read.
- **Rate limits.** Each caller has a bucket shared by both surfaces: `sdlc.agents.rate-limit`, 120
  requests a minute with a burst of 30. The anonymous reader is limited by its address.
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
