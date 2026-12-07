<!-- GENERATED FROM docs/adr/0021-mcp-server-and-persisted-queries-in-the-api.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0021: The MCP server and the agent query API live in the API, and ask it over loopback

## Status

Accepted. Implemented by [#31](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/31) and [#97](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/97). The
`context_pack` tool's answer, two text blocks with the manifest's citations, is
[ADR-0022](/adr/0022-context-packs-are-rendered-to-a-budget-by-rules) (#79).

## Context

Two issues ask for one thing from two sides: a way for AI agents to ask the graph.

- [#31](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/31) asks for a read-only GraphQL API of persisted queries for agents, behind
  the same policy as everything else, with limits, a rate limit, an audit trail, citations and
  metadata that says how fresh and how complete an answer is. It also asks for an MCP server.
- [#97](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/97) asks for that MCP server to be generated from the ontology registry, so
  a new type, property, enum value, edge or template reaches every agent with no tool written by
  hand. It asks for read tools, an upsert tool for each writable type, the API's own errors as tool
  errors, and a test that fails when the tools and the registry part.

The owner added constraints:

- Every tool call and persisted query goes through the same decision path and redaction as REST and
  GraphQL ([ADR-0020](/adr/0020-one-authorisation-policy-evaluated-in-process)), and agents are held
  to it.
- The read tools must work for the anonymous reader of the read-only dogfood exactly as the REST
  reads do.
- The context pack ([#96](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/96)) must be a tool.
- MCP is served over streamable HTTP from the existing backend process, by an established Java SDK
  from Maven Central, at a pinned version.

## Decision

### Where it runs

The MCP server runs at `/mcp` in the API's own process. It uses the Model Context Protocol Java
SDK, `io.modelcontextprotocol.sdk:mcp-core` and `mcp-json-jackson2`, **version 1.1.5**, pinned in
`backend/build.gradle.kts`. The SDK's `HttpServletStatelessServerTransport` is registered as a
servlet beside Spring MVC, so the API's security filter chain runs in front of it. Version 1.1.5
was chosen over 2.x because 2.x needs a Reactor release candidate, and Spring Boot 3.5 manages
Reactor 3.7.

The server is **stateless**. Each JSON-RPC request is answered with one JSON response. There are no
sessions, no event stream to resume and no server-to-client requests. Any instance can answer any
call. That fits the dogfood's one machine, and a scaled deployment needs no sticky sessions.

### Each tool is the REST request it stands for

A tool call is not answered by calling the application services directly. It is made as the REST
request it stands for, over loopback (`http://127.0.0.1:<port>`, never through a proxy), with the
caller's own `Authorization` header and request id. So `get_node` is
`GET /api/v1/nodes/{type}/by-key`, `blast_radius` is `GET /api/v1/graph/impact`, `context_pack` is
`POST /api/v1/context-pack`, and `upsert_Service` is `POST /api/v1/nodes/Service`. When the node
already exists, the upsert becomes a `PUT` at the key the API names in its 409.

As a result, a tool call is decided exactly as the REST request is, by construction rather than by
care:

- the token and the service principal registry;
- the read-only guard;
- the policy's decision and its redaction;
- the validation, and every refusal.

Nothing in the MCP layer can widen what a caller may do, because the MCP layer decides nothing. The
cost is one local HTTP round trip per call, a few milliseconds, which is small beside a language
model's turn.

`/mcp` itself is a read (`graph:read`, action `query`, a filtered endpoint), because it returns
nothing of the graph by itself. It is listed in `ReadsOverPost`, so the read-only guard and the
anonymous read-only mode let it through. A write tool is refused by the guards in front of the node
API, where every write is refused.

A successful result is `{"result": <the API's answer>, "citations": [...]}` as `structuredContent`,
with the same JSON as text. Each citation names a node or edge the answer names, with its source,
when it was observed, its confidence, whether it was inferred, and whether it is stale. A refusal is
a tool error (`isError: true`). Its text is the refusal's kind, then the API's body exactly as
written:

```text
forbidden: {"error":"policy denied","policy":"roles","reason":"the role viewer may not create Team"}
invalid: {"errors":[{"field":"defaultBranch","message":"defaultBranch is required"}]}
```

The kinds are `invalid` (400), `unauthenticated` (401), `forbidden` (403), `not_found` (404),
`conflict` (409), `rate_limited` (429), `unavailable` (503) and `error`.

### The tools are generated

`./gradlew generateOntology` writes `backend/src/main/resources/mcp/tools.json` from the registry,
beside the SDL, the TypeScript and the policy data, and `ontologyDriftCheck` fails while it is
stale. The manifest holds:

- **Eleven read tools:** `describe_ontology`, `find_node`, `resolve_node`, `get_node`,
  `list_edges`, `traverse`, `blast_radius`, `who_owns`, `why_deploy_failed`, `context_pack` and
  `evaluate_policy`. Their enums are the registry's node types, edge types and templates.
- **One `upsert_<Type>` per type a person may write.** Its `props` schema is the type's properties,
  with their types, formats, enums, examples, deprecations and required flags.

Meta types (`Ontology`, `SyncRun`, `ConnectorState`, `NodeVersion`, `OntologyMigration` and
`ServicePrincipal`) are the application's own records and have no tool.

At startup, `McpToolCatalog.verify` holds the manifest to the registry the application loaded. A
build whose tools and types have parted does not start, and `McpToolCatalogTest` is the same check
in the unit suite.

### The agent query API

`POST /graphql/agent` runs only the documents under `graphql/persisted/`, one query each, named for
its file:

- `findNode`
- `nodeNeighbourhood`
- `blastRadius`
- `whoOwns`
- `whyDeployFailed`
- `recentDeployments`
- `openIncidentsForRepo`

`generatePersistedQueryManifest` addresses each by the SHA-256 of its text in
`graphql/persisted-queries.json`, and `persistedQueryManifestCheck` (part of `check`) holds the two
together. A request names a query by its hash, by its name, or in the Apollo APQ form. An inline
document is refused with `400 persisted_query_required`.

The gate (`ScopeGate`) puts the persisted document to the policy, as it does a `/graphql`
document, so the query is decided before it runs. Its context says `api: agent`. The resolvers
filter and redact as they do on `/graphql`.

Then the endpoint:

- bounds the query's depth and complexity before it runs, and each list it answers after;
- rate limits the caller;
- records the query;
- answers GraphQL's own result with `extensions.meta`: the query's id and name, the policy
  revision, each source's lag in seconds, `truncatedByPolicy` (nodes the policy filter withheld)
  and `truncatedByLimit` (list items cut).

### Shared by both

- **A rate limit per caller.** A token bucket (`sdlc.agents.rate-limit`, 120 a minute, burst 30)
  keyed by subject. The anonymous reader is keyed by its address, which behind the web interface's
  nginx is the last `X-Forwarded-For` entry. In memory, per instance.
- **An audit.** The log event `agent.query` and the counter
  `sdlc_agent_queries_total{surface, name, kind, outcome}`. The name is a tool's or a persisted
  query's, so the label's cardinality is fixed.
- **New reads behind `resolve_node` and `find_node`.** `GET /api/v1/resolve` turns an identifier in
  any form into a node: a node id, a git remote, an ARN, a ServiceNow `sysId` or number, or a bare
  key. `GET /api/v1/search` searches names and keys. `GET /api/v1/agent/queries` lists the
  persisted queries. The first two answer the node API's own shapes, so the policy filters them
  like any node read.

### The one policy rule that is new

`agents.api` refuses a subject whose kind is in `data.sdlc.config.agent_api.refused_kinds` on the
agent query API. The shipped list is `["user"]`. A person uses `/graphql`, where the same queries
are open to them, and the agent API's limits and audit stay about agents. Agents, services and the
anonymous reader are let through. Nothing else the policy decides changes. The bundle's revision is
`sdlc-authz-1.1.0`.

The rule is not applied to `/mcp`. People use MCP clients too, and an MCP call is decided as the
REST request it stands for, which a person may already make.

## Where the issues conflicted, and what was chosen

| Question | #31 | #97 | Chosen, and why |
| --- | --- | --- | --- |
| Where the server runs | A server | A separate `mcp-server` module, stdio and HTTP | In the API's process, streamable HTTP only: the owner's constraint, one deployable, and no second copy of the policy wiring. An MCP client that speaks only stdio bridges with `npx mcp-remote`. |
| How a tool reads the graph | Persisted GraphQL queries | The REST API | The REST API over loopback: every tool has a REST twin already, including writes and the context pack, which have no GraphQL query an agent may persist. The persisted queries are a second surface for agents that prefer GraphQL. |
| Tool names | `find_node`, `blast_radius`, ... | `get_node`, `traverse`, `upsert_<Type>`, ... | The union, one name per read: the eleven read tools above. |
| `traverse` | Its own walk, with `asOf` and a limit | | The neighbourhood read (`/api/v1/graph/neighbourhood`), depth 1 to 3, with no `asOf` or limit: that read has neither, and adding them is its own change. |
| `why_deploy_failed` | By repository and environment, or by deployment | | By deployment id only, as `GET /api/v1/graph/why-failed` takes it. |
| `openIncidentsForRepo` | Open incidents | | The incidents recorded against a repository, with their state and `resolvedAt`: GraphQL has no incident filter, and an agent can tell an open one from those fields. |
| An agent's identity | An OAuth client | A service principal | A service principal of kind `agent` ([Authentication](/guide/auth#service-principals)): a token's `azp` names a registered client, as it does for every service. |
| Writes | Read-only | Upserts | Both: the GraphQL surface is read-only, and the MCP surface writes only through the node API, under the same scopes, roles and read-only guard. |

## Consequences

- An ontology change reaches every agent at the next build. Forgetting to regenerate fails the
  build, and the running API refuses to start on a manifest it does not match.
- One decision path decides REST, GraphQL, the agent query API and MCP. A policy change is a change
  for every surface at once.
- The MCP endpoint adds a loopback HTTP call per tool call. Both halves are counted in
  `http_server_requests_seconds`, the outer one under `uri="/mcp"`.
- The rate limit is per instance. A deployment of several instances multiplies it, which is
  acceptable for protecting an instance from one noisy caller; a shared limit would need a store.
- The dogfood's nginx proxies `/mcp` and `/graphql/agent`, and only those, so the rest of GraphQL
  stays private as before. The dogfood is read-only, so its MCP clients get the read tools, and
  every write tool answers `forbidden: {"error":"this instance is read-only"}`.
- The SDK's transport has a DNS-rebinding guard, which is left off. The API authenticates by bearer
  token, never by cookie, so a page in a browser cannot borrow a caller's credentials.
