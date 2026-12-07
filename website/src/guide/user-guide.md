<!-- GENERATED FROM docs/USER-GUIDE.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# User guide

This guide describes what the application does today, as a person using the web interface or a
program calling the API. It is deliberately limited to what is built; the [roadmap](/reference/roadmap)
says what is planned, and the [ontology guide](/guide/ontology) explains the model in depth.

If you do not have a running instance yet, [getting started](/guide/getting-started) comes first.

## What the graph holds

Everything in the graph is a **node** of a type the ontology declares, connected by **edges** of a
type the ontology declares. The current registry is ontology 1.1.0. It includes the nine types that
describe running software: Repository, Team, Service, Pipeline, Artifact, Deployment, Environment,
CloudResource and ConfigurationItem. It adds Change, PullRequest and ExternalWorkItem, which trace a
deployment back to the work it delivered. Meta types such as Ontology and SyncRun describe the graph
itself. Every node type and relationship type, with which node types each relationship may connect,
is listed in the [ontology reference](/guide/ontology#relationship-types).

Three things hold for every node, whichever type it is:

- **Its key is derived from its properties.** A repository's key is `host/org/name`, a team's is
  its lowercased name, a cloud resource's is `provider:resourceId`. You never choose a key, and
  restating the same thing twice lands on the same node rather than creating a second one.
- **Its identity cannot be edited.** Changing the properties the key is derived from would
  describe a different thing, so those properties are refused on update. Create the other thing
  instead.
- **It carries provenance.** Which source system asserted it, when, with what confidence, and
  whether it was inferred. Today every node and edge is written by a person through the interface
  or the API, so the source is always `manual` with confidence 1.0; connectors that write other
  values are [planned](/guide/adapters).

## The web interface

The interface is a Vue single-page application. Its header reads **RepoDataGraph**, the working
name the frontend package still carries, with shortcuts to Repositories, Teams and Services. Every
screen is built from the ontology the backend serves at `GET /api/v1/ontology`, so a type added to
the registry appears in the interface without a frontend change.

### Browsing nodes

Opening the interface shows the **Repository** list. The header of every page has a link per node
type in the registry, and links to the connectors and the sync run history. The graph's own
bookkeeping types (`Ontology`, `SyncRun`, `ConnectorState`) are left out of it; their lists are still
at `/nodes/<type>`. Each list shows the node's key, which links to the node's page, and the first
three properties the registry declares for that type.

Above a list, a warning names each source system that is behind its freshness window: how far
behind it is, and the window, or that it has never synced (#93). Nothing is shown while every source
is within its window, or when the interface cannot tell.

The footer of every page says which ontology version and which build (the short commit) are
serving, and `read-only` when the instance refuses writes. An address the interface does not know
shows a "Page not found" page with a link back to the graph.

A list shows the first page of nodes only, fifty by default. There is no search, filtering or
sorting yet, and no page control; a type with more than fifty nodes shows the first fifty in key
order.

### Creating a node

Press **New** on a list. The form is generated from the registry: every declared property gets a
field of the right shape — text for strings, a number box for integers, a date-time picker for
instants, a checkbox for booleans, and a chip input for lists, where Enter or leaving the field
adds a value and `×` removes one. Properties the registry marks required are starred, and the form
refuses to submit until they have a value.

Fill in what you know and press **Save**. The node's page opens with the key the server derived.
Two kinds of refusal are worth knowing about:

- **A node with this identity already exists.** Something with the same derived key is already in
  the graph. Open it from the list and edit it instead.
- A field-level message such as `name is required` or `expected int`. The server validates every
  property against the registry and reports all problems at once, each under its own field.

Some types need more than their required fields to derive a key. A Repository's identity is
`host`, `org` and `name`, but the simplest way to give it is `url`: any git remote form —
`https://github.com/acme/payments`, `git@github.com:acme/payments.git`, `ssh://…` — or the bare
`acme/payments` shorthand, which assumes `github.com`. All of them derive the same key,
`github.com/acme/payments`. An Artifact needs either a `digest` or a `version` alongside its name.
A request that cannot derive a key is refused with `cannot derive identity` and the reason.

An instant is entered in UTC and saved as the instant it names. For example, `2026-09-13 10:00`
typed into a Change's `committedAt` is stored as `2026-09-13T10:00:00Z`, whatever your browser's
time zone.

An ExternalWorkItem is keyed by its `uri`, exactly as you type it, so give the URI the owning
system uses. The browser address encodes its `//`, but the page and its edit form work as they do
for any other node.

### Editing a node

On a node's page press **Edit**. The form is the same as for creation, except that the properties
forming the node's identity are disabled, with the note *Part of this node's identity, so it cannot
be changed*. Save writes the other properties back; the key and the id do not change.

### Relationships

A node's page lists its relationships under **Relationships**, grouped by the name the relationship
has *from that node's point of view*. One edge has two names: a repository sees `OWNED_BY` where
the team at the other end sees `OWNS`. Each entry links to the node at the other end, shows the
edge's own properties, and has a `×` to remove it. Removing it from either end removes the one
stored edge. A relationship that a rule inferred, rather than one a person or a system stated, has
an **inferred** badge naming the rule and its confidence, for example `inferred · iac 70%`.

**Add relationship** opens a form offering only the relationship types the ontology allows from
this node's type. Choose one, then type in the **Target** box to search for the node at the other
end; up to ten matching keys are suggested from the first page of that type, and picking one
confirms it. A relationship with its own properties, such as `DEPENDS_ON`'s `kind`, shows those
fields too; a property with a fixed set of values is offered as a drop-down. **Add** creates the
edge and it appears immediately under its display name.

Refusals here are:

- **The ontology does not allow that relationship** — the two node types are not a permitted pair.
- **One end of that relationship does not exist.**
- **A node cannot be related to itself.**

### Deleting a node

**Delete** on a node's page removes it if nothing is related to it. If it still has edges, the
page says how many and asks whether to **Delete it and its edges**; confirming removes the node and
every edge attached to it, in one operation.

### Provenance

At the foot of a node's page, **Provenance** shows the source system, the confidence, when the fact
was ingested, whether it was inferred, who wrote it and what kind of principal they were. Through the
interface these are always `manual`, `1`, the time of the write, `no`, your account's subject, and
`user`. A fact a registered connector or agent wrote through the API names it, says `service`, and
adds **on behalf of team** with the team that owns it. A fact a scheduled connector run or an ingest
endpoint wrote, or one written before writers were recorded, says `not recorded`. Nothing new is ever
written by `anonymous`: an instance without a login accepts no writes (#118).

A **stale** badge beside the heading means the node's source has not stated it again within the
source's freshness window, so it may no longer match reality (#93). A node you wrote by hand turns
stale a day after you last saved it; saving it again, unchanged, is how to say it still holds.

### History

Under Provenance, **History** lists the node's earlier sets of values, newest first (#33). Each entry
says when those values held and, for each property that differs from the version after it, what it
was then, as `name: value`; one that ended because the node was closed says so and why
(`source-deleted`, `missing-from-sync`, `manual` and so on). Saving a node unchanged adds nothing to
its history. A node that never changed shows only when its current values began.

### Signing in

An instance with an identity provider sends you to its login page before showing anything, and back
to the page you asked for afterwards. The header then shows who you are signed in as, with
**Sign out** beside it. Your session is renewed in the background while the tab is open; if it
cannot be, the next request takes you back to the login page rather than failing. The default
compose stack signs you in with its Keycloak: `dan`, password `dan`. An instance without an identity
provider, such as the dogfood instance, has no login and can only be read: it shows no way to create,
edit or delete anything ([Read-only instances](#read-only-instances)).

### Connectors and sync runs

**Connectors** lists every connector the backend knows, enabled or not, with its source system, its
health, its last run's status and how long ago it last succeeded. A connector that has never
succeeded says `never`. An enabled connector that has gone longer than its freshness threshold
without a success is marked `stale`; hovering over the age shows the threshold
([Adapters](/guide/adapters#freshness)). **Sync now** asks an enabled connector for an incremental run.

**Sync runs** (`/sync-runs`) is the history of every connector's runs, newest first, twenty to a
page: the connector, the mode, a status chip (`RUNNING`, `SUCCESS`, `PARTIAL` or `FAILED`), when it
started (in UTC), how long it took, the nodes, edges and tombstones it wrote, and the start of its
error. The list can be narrowed by connector, by status and by when runs started; the times in the
filters are read as UTC. Choosing a run opens it in a drawer with its whole error, its watermark and
the connector's `details` as JSON. **Re-run** there asks that connector for another run, in full if
the run was a full one and incrementally otherwise, and the new run appears at the top of the list.
On a [read-only instance](#read-only-instances) the button is disabled and says why.

The web interface does not show them yet, but every run also records what it **wrote** (created
or changed), what it left **unchanged** (stated again exactly as the graph held it), what **failed**
(could not be read or written) and the **connector version** that ran. `GET /api/v1/sync-runs` and
`GET /api/v1/sync-runs/{id}` return them as `written`, `unchanged`, `failed` and `connectorVersion`,
so a scheduled run over an estate that did not move can be seen to have written nothing
([Adapters](/guide/adapters#what-a-run-records)).

The GitHub connector fills in repositories, the teams their CODEOWNERS name, a pipeline per
workflow file and the dependencies their manifests declare. A dependency on a package another
repository publishes points at that repository and is drawn dashed, as an inference; one on a
third-party package points at a library. A fork shows what it was forked from as `forkOf`
([Adapters](/guide/adapters#the-github-connector)).

### The graph view

**Graph** in the header, or **View in graph** on any node's page, draws a node's neighbourhood
(`/graph/<Type>:<key>`; `/graph` alone asks which node to start from). Nodes are coloured by type
and labelled by their type's display property; an edge a system reported is solid, and one a rule
inferred is dashed and fainter the less confident it is. The legend under the canvas says so.

- **Depth** (1 to 3), **Direction** (`both`, `out` along the stored edges, `in` against them) and
  the **Node types** and **Edge types** boxes narrow what is drawn. They are kept in the address,
  so a narrowed view is a link you can send. The graph's own bookkeeping types are not offered.
- Tapping a node opens a drawer with its key, properties and provenance. **Open** goes to its page;
  **Expand** (or double-tapping the node) adds its own neighbourhood beside it without moving
  anything already drawn.
- **Blast radius** marks, in red, what a change to the selected node would reach, or to the node
  the view started from when none is selected, dims the rest, and counts what it reaches by type.
  It is the [blast radius](#blast-radius-failed-deployments-and-owners) query to the view's depth,
  counting links held with confidence 0.5 or more.
- **Fit** fits the drawing to the canvas. At most 500 nodes are drawn; past that the view says
  `Showing 500 of more nodes; narrow the filters`.

It works signed in and on an instance without a login alike: it only reads.

### The links page

**Links** in the header (`/links/candidates`) lists the repositories that the link engine proposes
as owners of cloud resources ([#28](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/28),
[Ontology](/guide/ontology#linking-code-to-infrastructure)). By default it shows the open candidates,
strongest first. A candidate is open when it is:

- **pending**, meaning its evidence was below the ownership threshold; or
- **conflict**, meaning its evidence was strong but another repository's was stronger, or equally
  strong.

Each row shows the resource and its cloud, the repository, the rule, a confidence bar, and the
status. **Evidence** shows what the rule found. You can filter by status (including `rejected` and
`superseded`), provider, minimum confidence and search text.

Someone holding `graph:write` sees three more controls:

- **Accept** makes the repository the resource's manual owner. It closes the resource's other
  owners and supersedes its other candidates.
- **Reject** records who rejected the candidate and when. The engine does not propose it again while
  its evidence is the same.
- **Run resolution** starts a resolution, waits for its sync run, and lists what it found.

Without a login, or with only `graph:read`, the page is read-only.

### The review page

**Review** in the header (`/review/proposals`) lists the facts agents propose and nobody has decided
yet, oldest first ([#74](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/74), [Ontology](/guide/ontology#proposals)). Each row shows what
the proposal asserts - a relationship's type and its two ends, or a node - who proposed it, a
confidence bar, the agent's rationale and its evidence, a link where the evidence is one. **Type**
narrows the list; `CANDIDATE_LINK` shows the link engine's candidates.

Someone holding `graph:write` may decide:

- **Accept** writes the fact as your own word: the relationship or node appears with source
  `manual`, not inferred. The proposal leaves the list.
- **Reject** asks why. The reason is kept, and an agent proposing the same fact again is told it.

Without a login, or with only `graph:read`, the page is read-only. An agent may never decide.

### Agent activity and the agents page

A node's page ends with **Agent activity**: the decisions agents recorded about the node, newest
first ([ADR-0026](/adr/0026-agents-record-what-they-did-in-a-decision-ledger)). Each shows the
agent, what it did (`act`, `abstain`, `propose`, `escalate` and the action, such as `open-pr`), when,
its rationale, how many facts it cited, and a badge for each outcome: green for a deployment that
succeeded, a merged pull request or an accepted proposal, red for a failed deployment, a closed pull
request, an incident or a rejected proposal. Citations of facts you may not see are counted, not
shown.

**Agents** in the header (`/admin/agents`) lists every run, newest first, with its agent, goal,
status and how many queries and decisions it made. **Agent** and **Status** narrow it; **Apply**
reads it again. Open a run by its agent's name to see its decisions, each with its target, rationale,
the `Sdlc-Decision:` trailer that links an outcome back, and what came of it.

### Answer quality

**Eval** in the header (`/admin/eval`) shows how well the graph answered the golden questions on the
latest published run of the evaluation harness
([ADR-0027](/adr/0027-answer-quality-is-scored-against-golden-questions)): whether the run passed,
the build, ontology and policy it evaluated, the overall F1, and each query type's precision, recall,
F1, edge F1, p95 latency and a line of its F1 over the recent runs. Open a question by its id to see
the nodes its answer missed, the ones it returned that were not expected, and why it failed.

### The lifecycle page

**Lifecycle** in the header (`/admin/lifecycle`) shows how the graph keeps its data over time
([Ontology](/guide/ontology#history-retirement-and-archival)):

- **Ontology migrations**: whether the graph is on the build's ontology version and, if not, which
  migrations are pending. Someone holding `graph:admin` sees **Apply**.
- **Archive**: whether archival is on, in which mode and on what schedule, and how many closed nodes
  and relationships are older than the retention. With archival on, `graph:admin` sees
  **Rehearse the archive**, which counts what a run would take and changes nothing. The page never
  runs a real archive; that is the schedule's job, or an administrator's through the API.
- **Versions**: how many earlier sets of values a node keeps, and for which types none are kept.
- **What each connector stops reporting**: each connector's rule for what a full sync no longer
  mentions, and its grace period ([Adapters](/guide/adapters#per-connector-rules-and-grace-periods)).

Anyone who can read the graph can read the page. Without a login it offers no controls; signed in
to a [read-only instance](#read-only-instances), they are refused like any other write.

### What the interface does not do yet

There is no free-text search; the interface shows every node to anyone who can reach it. The API described next can answer
some questions the interface cannot show, and the [roadmap](/reference/roadmap) tracks the rest.

## The REST API

The API is served at `http://localhost:8080/api/v1` by default, documented interactively at
`/swagger-ui.html`, and listed endpoint by endpoint in the generated
[API reference](/reference/api). Requests and responses are JSON.

Every request under `/api` and `/graphql` needs a bearer JWT from the instance's identity provider
(`Authorization: Bearer <token>`; [Authentication](/guide/auth#getting-a-token) says how to get one),
unless the instance has none and runs read-only, when reads need no token and every write is
refused ([Read-only instances](#read-only-instances)). Without a valid token the answer is
`401 {"error": "authentication required"}` with a `WWW-Authenticate: Bearer` challenge; why a token
was refused is not said. What a token may do is set by its scopes: `graph:read` for every `GET` and
GraphQL query, `graph:write` for every `POST`, `PUT`, `PATCH`, `DELETE` and GraphQL mutation. A token
without the one a request needs gets
`403 {"error": "insufficient scope", "required": ["graph:write"], "held": ["graph:read"]}`, GraphQL
included, and the web interface does not offer a user controls their scopes would not allow. A few
paths need no token and no scope: the health probes, `/actuator/info`, `/actuator/prometheus`, the ontology document, the
API documentation, the webhook receivers (which check the sender's signature) and the ingest
endpoints (which have their own bearer token). Every write records the token's subject as
`writtenBy`, and `principalType: "user"`, in its provenance.

A connector or an agent calls the API with a client-credentials token instead, once a user has
registered its client as a service principal with `POST /api/v1/service-principals`. Until then, and
after it is deregistered, it gets `403 {"error": "unregistered service principal", "clientId": ...}`.
Its writes record its registered name, `principalType: "service"` and `onBehalfOfTeam`.
[Authentication and principals](/guide/auth) covers registering one and setting up its client.

Node ids take the form `Type:key`, for example `Repository:github.com/acme/payments` or
`Team:platform`. Where a key appears in a URL path it is the raw key, slashes included, so
`GET /api/v1/nodes/Repository/github.com/acme/payments` is a valid request.

### Ontology

| Request | Result |
| --- | --- |
| `GET /api/v1/ontology` | The whole registry: version, node types with their properties and identity, edge types with their permitted ends and inverse. Cacheable; carries an `ETag`. |
| `GET /api/v1/ontology/nodes/{type}` | One node type, or `404 {error: "unknown node type", type}` |

The response is exactly the content of `backend/src/main/resources/ontology/v1/ontology.json`,
which the build generates from the registry, so a client can use that file as a fixture.

### Nodes

`/api/v1/nodes/{type}` is one surface for every type in the registry. The type in the path must be
a declared one; anything else is `404 {error: "unknown node type", type}`.

| Request | Result |
| --- | --- |
| `POST /api/v1/nodes/{type}` with `{"props": {…}}` | `201`, the node with its derived `id` and `key`, and a `Location` header |
| `GET /api/v1/nodes/{type}?limit=&cursor=` | `200 {items, nextCursor}` in key order; `limit` is 1–500, default 50; pass `nextCursor` back as `cursor` for the next page |
| `GET /api/v1/nodes/{type}/{key}` | `200` the node, or `404` |
| `GET /api/v1/nodes/{type}/{key}?asOf=` an instant | `200` the node as it was then, or `404` unless it held then |
| `PUT /api/v1/nodes/{type}/{key}` with `{"props": {…}}` | `200` the updated node, same id and key |
| `PUT` as above with `"provenance": {"validTo": …}`, an instant | `200` the node, closed at that instant; `400` if that is before its `validFrom` |
| `DELETE /api/v1/nodes/{type}/{key}` | `204`, or `409 {error: "node has edges", edgeCount}` while edges remain |
| `DELETE /api/v1/nodes/{type}/{key}?cascade=true` | `204`, removing the node and its edges |
| `GET`, `PUT`, `DELETE /api/v1/nodes/{type}/by-key?key=` | The same three, with the key as a query parameter |

A key that holds `//`, which is every ExternalWorkItem's URI, cannot be sent in a path: the server
refuses a path holding `//`. Address such a node by key instead. For example, use
`GET /api/v1/nodes/ExternalWorkItem/by-key?key=chorus://task/01JABC`, with the key encoded as a
query value. The `Location` header of a created node with such a key already points there. The
`by-key` form works for any node.

A node in a response looks like this:

```json
{
  "id": "Team:platform",
  "type": "Team",
  "key": "platform",
  "props": { "name": "platform" },
  "provenance": {
    "sourceSystem": "manual",
    "sourceId": null,
    "ingestedAt": "2026-09-13T10:15:00Z",
    "observedAt": null,
    "confidence": 1.0,
    "inferred": false,
    "validFrom": "2026-09-13T10:15:00Z",
    "validTo": null,
    "syncRunId": null,
    "stale": false
  }
}
```

`stale` is computed on every read: true when the node is current and its source last stated it
longer ago than the source's freshness window. `asOf` is an ISO-8601 instant such as
`2026-09-30T01:30:00Z`; anything else is `400` naming `asOf`. Both are explained in
[Ontology](/guide/ontology#freshness-and-reading-as-of-an-instant). `GET /api/v1/freshness` says how
far behind each source is, as `{sources: [{source, window, windowSeconds, lastSuccessAt,
lagSeconds, lagging}]}`.

What is refused, and how it is reported:

| Problem | Response |
| --- | --- |
| Required property missing or blank | `400 {errors: [{field, message: "<name> is required"}]}` |
| Value of the wrong type | `400 {errors: [{field, message: "expected int"}]}` (or the declared type name) |
| Property the registry does not declare, or `id`/`key` supplied | `400 {errors: [{field, message: "not in ontology"}]}` |
| Key cannot be derived from the properties given | `400 {error: "cannot derive identity", detail}` |
| Derived key already held by another node | `409 {error: "node exists", existingId}` |
| Update that would derive a different key | `409 {error: "identity properties are immutable", fields}` |

Every property problem in a request is reported together, each against its own field.

### Edges

`/api/v1/edges` is one surface for every relationship type. Node ids travel in the body or as query
parameters rather than in the path, because a derived key can contain slashes.

| Request | Result |
| --- | --- |
| `POST /api/v1/edges` with `{type, fromId, toId, props?}` | `201` with `inverse` and both ends; `200` when the edge was already there |
| `GET /api/v1/edges?nodeId=&direction=&edgeType=` | `200 {items}`; `direction` is `in`, `out` or omitted for both; `edgeType` filters to one type |
| `GET /api/v1/edges?nodeId=&asOf=` an instant | Only the edges that held then, to nodes that held then |
| `DELETE /api/v1/edges?type=&fromId=&toId=` | `204`, or `404` when there is no such edge |

Each listed edge carries `type`, `inverse`, `direction`, `displayName` (the name from the asking
node's side, already resolved), `other` (the node at the far end), `props` and `provenance`.

| Problem | Response |
| --- | --- |
| Type not in the registry | `400 {error: "unknown edge type", type}` |
| Ends the ontology does not permit | `400 {error: "edge not allowed", allowed: [{from, to}]}` |
| Either end missing | `404 {error: "node not found", missing: [...]}` |
| Both ends the same node | `400 {error: "self edge", nodeId}` |
| Edge property missing, wrong type, undeclared, or outside its enum | `400 {errors: [{field, message}]}` |

`DEPENDS_ON` requires `kind`, one of `library`, `api`, `event` or `data`, and accepts `manifest`.
`OWNS_RESOURCE` accepts `rule` and `BUILT_FROM` accepts `commitSha`; both are optional. Prefer
`/api/v1/links/manual` for stating an owner, so the link engine knows a person said it.

### Traversals

These answer the questions the graph was built for, for one repository at a time. `repoId` is the
repository's key. Prefer the query-parameter form, because a key with slashes cannot be placed in a
path segment.

| Request | Result |
| --- | --- |
| `GET /api/v1/graph/dependencies?repoId=` | Repositories this one `DEPENDS_ON` |
| `GET /api/v1/graph/dependents?repoId=` | Repositories that depend on this one |
| `GET /api/v1/graph/cloud-resources?repoId=` | Cloud resources this repository `OWNS_RESOURCE` |
| `GET /api/v1/graph/deployments?repoId=` | Deployments reached through artifacts `BUILT_FROM` this repository |

`GET /api/v1/graph/repositories/{repoId}/…` offers the same four plus `team`, `pipelines`,
`servicenow`, `audit` and `impact`. `impact` is deprecated: it returns `{repoId, dependents,
cloudResources, deployments}` with a `Deprecation` header and a `Link` to its successor below.
`audit` reads from an external FactStore service configured by `FACTSTORE_URL` (default
`http://localhost:8090`) that the compose stack does not include, so it returns an empty list unless
one is running.

### Blast radius, failed deployments and owners

These walk several hops, along the edges the ontology flags, and explain every answer with a path
and a confidence ([Ontology](/guide/ontology#traversal-semantics) has the rules).

| Request | Result |
| --- | --- |
| `GET /api/v1/graph/impact?nodeId=Repository:github.com/acme/shared-lib` | Every node a change reaches, with its distance, confidence, inferred flag and path, and counts by type. `depth` 1..5 (3), `minConfidence` 0..1 (0.5), `direction` `downstream` or `upstream` |
| `GET /api/v1/graph/why-failed?deploymentId=Deployment:<key>` | The deployment's commit, repository, pipeline and environment, the last success before it, the dependencies deployed there since, the reasons, and `precedingDecisions`: what agents decided about its repository or artifact since that success, with what came of each |
| `GET /api/v1/graph/owners?nodeId=CloudResource:aws:<arn>` | The teams that own a node, directly or through the repository it came from, with the path that says so |
| `GET /api/v1/graph/neighbourhood?nodeId=Repository:github.com/acme/payments` | The nodes around one, and the edges between them, as the graph view draws them. `depth` 1..3 (1), `nodeTypes` and `edgeTypes` comma separated, `direction` `in`, `out` or `both` (both); at most 500 nodes, with `truncated` saying there were more ([Ontology](/guide/ontology#the-neighbourhood-of-a-node)) |

Encode the id as a query value: a Deployment key holds `#`, which is `%23`. A malformed parameter is
`400 {error, field}` naming it; a node that does not exist is `404`.

### Impact of a change

`POST /api/v1/impact` answers what a change to a repository reaches, ranked for a coding agent's
context pack: each hit with a score, the environment it runs in, its owners and a citation of the
facts behind it, in an order that does not change between identical requests
([Ontology](/guide/ontology#impact-of-a-change-ranked-for-an-agent) has the formula).

```bash
curl -s -X POST http://localhost:8080/api/v1/impact \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"repositoryKey": "github.com/acme/payments", "paths": ["infra/db.tf"], "depth": 2, "limit": 50}'
```

`depth` is 1 to 4 (default 2), `limit` 1 to 500 (default 50). The answer says whether the `paths`
could be read against the repository's IaC and manifest index (`pathFilter`). It also says whether a
`sha` narrowed it (`changeScope`):

- `applied`: the sha names a Change in the repository. The answer then keeps only deployments whose
  Artifact CONTAINS that Change, and leaves out anything reached only through the others.
- `unknown`: no Change matches the sha. The answer is not narrowed.
- `not_requested`: no sha was given.

A sha matches a Change when it starts the Change's sha, or the Change's sha starts it. It is matched
in any case. A production deployment outranks a staging one only when
the environments say which is which: give each Environment a `tier` (`production`,
`pre_production`, `development` or `other`; unset reads as `other`). It needs only `graph:read`.

### A context pack for a task

`POST /api/v1/context-pack` ([#96](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/96))
answers with the bounded subgraph a task needs: a registry template walked from one node, at most
`budget` nodes, nearest and most confident first, each node and edge with a one-line provenance
summary and each edge with the manifest, rule or commit it rests on
([Ontology](/guide/ontology#context-packs-the-subgraph-a-task-needs) has the templates and the order).

```bash
curl -s -X POST http://localhost:8080/api/v1/context-pack \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"startId": "CloudResource:aws:arn:aws:s3:::ledger", "template": "data-consumers", "budget": 50}'
```

Three templates ship: `change-impact` from a Repository or Service, `incident-triage` and
`data-consumers` from a CloudResource; `GET /api/v1/ontology` lists them under `templates`. `budget`
is required, 1 to 500. The answer's `reached`, `cut` and `truncated` say how much the budget left
out, and `asOf` reads the graph as it was at an instant. It needs only `graph:read`.

### Where a work item is live, and what a deployment carried

Change lineage ([#85](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/85)) follows the
chain from a deployment to the work behind it:

- the Artifact that was DEPLOYED_TO a Deployment,
- the Changes the Artifact CONTAINS,
- and the ExternalWorkItems each Change IMPLEMENTS.

Both questions need only `graph:read`. Both take their input as a query parameter, because a URI and
a Deployment key hold characters no path can carry.

```bash
curl -s -G http://localhost:8080/api/v1/work-items/deployments \
  -H "Authorization: Bearer $TOKEN" --data-urlencode 'uri=chorus://task/01JABC'
curl -s -G http://localhost:8080/api/v1/deployments/work-items \
  -H "Authorization: Bearer $TOKEN" --data-urlencode 'deploymentId=Deployment:acme/payments:1.4.0#production#1789297200'
```

The first answers `{workItem, deployments}`. Deployments are listed most recent first. Each one
lists:

- its `environment`,
- the `artifacts` that carried the work item,
- the `changes` that carried it.

A work item nothing has deployed yet has an empty `deployments` list.

The second answers `{deployment, lineage, changes, workItems}`. `lineage` is `known`, or `unknown`
when no artifact of the deployment contains any Change. When it is `unknown`, the empty lists mean
"the graph does not know", not "it carried nothing". `deploymentId` may be the full id or the bare
key.

A work item or deployment the graph does not hold is
`404 {"error": "node not found", "missing": [id]}`. A missing parameter is `400 {error, field}`.

#### Is it live, and where

The graph also says what each deployment did to the work items it carries, as events on the
[change feed](/guide/adapters#work-item-lifecycle-events)
([#89](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/89),
[ADR-0024](/adr/0024-derived-lifecycle-events-are-published-by-the-graph)). It compares each
deployment with the latest earlier successful deployment of the same artifact family to the same
environment:

| Event | Means |
| --- | --- |
| `work_item.live` | A successful deployment carries a change implementing the work item that the one before did not |
| `work_item.regressed` | A successful deployment stopped carrying a change implementing it: a rollback or a revert |
| `deployment.failed` | A deployment failed; `workItems` are the work items it would have made live |
| `deployment.lineage_unknown` | A deployment whose artifacts contain no change, so nothing is said about work items |

Follow only these with `ops=work_item.live,work_item.regressed` (or `ops=work_item.*`), and only
production with `environmentTiers=production`, on a page, the stream or a webhook subscription.

A consumer that missed some events asks where the work item stands now:

```bash
curl -s -G http://localhost:8080/api/v1/work-items/status \
  -H "Authorization: Bearer $TOKEN" --data-urlencode 'uri=chorus://task/01JABC'
```

It answers `{workItem, environments}`. Each environment a deployment of the work item's artifacts
reached has its `environment` (`id`, `key`, `tier`), a `state` and, unless the state is
`never_deployed`, the `deploymentId` and `deployedAt` of the deployment that decided it, with the
`changes` (shas) carrying the work item there. The most critical tier comes first.

| `state` | Means |
| --- | --- |
| `live` | The latest successful deployment there carries it |
| `regressed` | An earlier one carried it and the latest does not |
| `never_deployed` | No successful deployment there has carried it |
| `unknown` | The latest successful deployment there says nothing of its changes |

Where two services carry the same work item and disagree, `regressed` wins over `live`, `live` over
`unknown`, and `unknown` over `never_deployed`.

The Changes, PullRequests and work items are written through the node and edge APIs. No connector
populates them yet. They are saved straight into the graph, because the proposal queue that would
let someone review them first ([#74](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/74))
is not built. [ADR-0012](/adr/0012-external-work-items-are-references-not-copies) explains why a
work item is a reference to the owning system, not a copy of it.

### The repository endpoints

`/api/v1/repositories` predates the registry. It is kept so existing callers keep working, but
every response from it carries `Deprecation: true` and a `Link` header pointing at the successor.

| Request | Successor |
| --- | --- |
| `POST /api/v1/repositories` with `{url, defaultBranch, topics, codeowners, …}` | `POST /api/v1/nodes/Repository` |
| `GET /api/v1/repositories`, `GET`/`DELETE /api/v1/repositories/{id}` | the same under `/api/v1/nodes/Repository` |
| `POST /api/v1/repositories/{repoId}/{teams,cloud-resources,pipelines,servicenow,dependencies}/{id}` | `POST /api/v1/edges` |

New clients should not use them for writing. Three lookups on the same route answer questions the
node API does not, and read with `graph:read`
([#88](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/88)):

| Request | Answers |
| --- | --- |
| `GET /api/v1/repositories/by-provider/{provider}/{providerId}` | The repository holding that provider id, such as `github/123456`; `404` when none does, and `400` naming `provider` when it is not `github`, `gitlab` or `other` |
| `GET /api/v1/repositories?url={remote}` | A list holding the repository that remote, in any written form, resolves to, or an empty list |
| `GET /api/v1/repositories/by-key?key={host/org/name}` | The repository with that key, or `404` |

The last two also find a repository under a remote it had before a rename. Each response carries
`provider`, `providerId`, `previousKeys` and the derived `orgRepo`.
[ADR-0013](/adr/0013-provider-id-is-an-alias-not-the-key) explains why the provider id sits beside
the key rather than replacing it.

### Links

`/api/v1/links` resolves which repository owns each cloud resource and reviews what it proposed
(#28, [ADR-0019](/adr/0019-link-resolution-writes-only-what-it-can-explain)). Listing candidates
needs `graph:read`. Every other request needs `graph:write` and is refused on a read-only instance.

| Request | Result |
| --- | --- |
| `POST /api/v1/links/resolve` | `202 {syncRunId, mode}`. Starts a resolution of every resource (`FULL`), or of `{scope: {provider, accountId, repoKey}}` (`INCREMENTAL`). Follow it at `/api/v1/sync-runs/{syncRunId}` |
| `GET /api/v1/links/candidates?status=&provider=&minConfidence=&q=&page=&size=` | A page of candidates, strongest first: `{items: [{id, resource, repository, confidence, rule, evidence, status, createdAt, rejectedBy, rejectedAt}], page, size, totalElements, totalPages}`. `status` is comma-separated and defaults to `pending,conflict`. `q` searches the resource's key and name and the repository's key |
| `POST /api/v1/links/candidates/{id}/accept` | The manual owner it became: `{resource, repository, rule: "manual", confidence: 1.0, inferred: false, evidence, acceptedBy, sourceSystem}`. `404` for an unknown id, `409 {status}` for a decided candidate |
| `POST /api/v1/links/candidates/{id}/reject` | The candidate, now `rejected`, with `rejectedBy` and `rejectedAt`. `404` and `409` as above |
| `POST /api/v1/links/manual` `{resourceKey, repoKey}` | `201` with the manual owner. `404` if either end is missing, `409` if that manual link already stands |
| `DELETE /api/v1/links/manual?resourceKey=&repoKey=` | `204`. The link is closed with `validTo`, not deleted. `404` if no manual link stands |

### Proposals

`/api/v1/proposals` is the review queue
([ADR-0025](/adr/0025-agents-propose-facts-and-people-decide)). Reading it needs `graph:read`;
proposing (`propose`) and deciding (`review`) need `graph:write`, and an agent may never decide.

| Request | Result |
| --- | --- |
| `POST /api/v1/proposals[?force=true]` `{kind, payload: {type, props, fromId, toId}, confidence, rationale, evidence}` | `201` with the proposal, `pending` (or `accepted` by `auto` where auto-accept applies). `400` and `404` as the node or edge API would answer the fact; `400 {errors}` for a confidence of 1 or more, unbounded evidence, or a meta type. `409 {error: "proposal exists", existingId}`, `409 {error: "already asserted", id}` or `409 {error: "previously rejected", proposalId, reason}` |
| `GET /api/v1/proposals?status=&type=&proposedBy=&cursor=&limit=` | `{items, nextCursor}`, oldest first. `proposedBy` is an id or `kind:id`. `type=CANDIDATE_LINK` lists the link engine's candidates |
| `GET /api/v1/proposals/{id}` | The proposal. `404` for an unknown one, or one about a type the caller may not read |
| `POST /api/v1/proposals/{id}/accept` | `200` with the proposal, `accepted`, and `created`: the node's `id`, or the `edge` written. `409 {error: "cannot apply", errors}` when an end was deleted since; `409 {error: "proposal decided", status}` |
| `POST /api/v1/proposals/{id}/reject` `{reason}` | `200` with the proposal, `rejected`, and the reason. `400 {errors}` without a reason |

### Agent runs

`/api/v1/agent-runs` is the decision ledger
([ADR-0026](/adr/0026-agents-record-what-they-did-in-a-decision-ledger)). Reading it needs
`graph:read`; writing to it is `record`, also on `graph:read`, and only an agent or a service may.
Send `X-Sdlc-Run-Id: <id>` on `/graphql/agent`, `/mcp` or `POST /api/v1/context-pack` to record what
those answer as consulted by the run.

| Request | Result |
| --- | --- |
| `POST /api/v1/agent-runs` `{goal, host, externalRef}` | `201` with the run, `running`. `403 {error: "policy denied", policy: "agents.ledger"}` for a person |
| `POST /api/v1/agent-runs/{id}/decisions` `{kind, action, target, rationale, cites, citedEdges, riskAssessment}` | `201` with the decision, its `decisionRef` and the `trailer` to paste. `cites` is `[{nodeId, query}]` or `"auto"`. `404 {error: "nodes not found", missing}`; `403 {error: "not your run"}`; `409 {error: "run finished", status}` |
| `POST /api/v1/agent-runs/{id}/finish` `{status}` | `200` with the run, `succeeded`, `failed` or `abandoned`. `409` when it is finished already |
| `POST /api/v1/agent-runs/{id}/consulted` `{nodeIds, query}` | `204`: node ids a query elsewhere answered, recorded as consulted |
| `GET /api/v1/agent-runs?agentId=&status=&since=&cursor=&limit=` | `{items, nextCursor}`, newest first |
| `GET /api/v1/agent-runs/{id}` | The run with its `decisions`, their citations and outcomes |
| `GET /api/v1/graph/agent-activity?nodeId=&depth=&since=&limit=` | `{items: [{decision, run, citedCount, outcomes}], truncated, truncatedByPolicy}`, newest first. `depth` 0 or 1 (0) takes in the node's neighbours; `limit` 1..200 (50) |

A deployment report's `decisionRef`, or an `Sdlc-Decision: <ref>` line in its `commitMessage`, links
the deployment to the decision; so does `decisionRef` on a node written through the API, a
proposal, or ServiceNow's `u_sdlc_decision` field on an incident.

### Evaluation runs

`/api/v1/eval` serves the runs the answer-quality harness published
([ADR-0027](/adr/0027-answer-quality-is-scored-against-golden-questions)) to any caller with
`graph:read`. A run is published by the harness, never over the API.

| Request | Result |
| --- | --- |
| `GET /api/v1/eval/latest` | The latest report with its `id`: `runAt`, `gitSha`, `ontologyVersion`, `policyRevision`, `passed`, `overall`, `byType`, `questions` (each with its scores, `missing`, `unexpected`, edges, `forbiddenHits` and `failures`) and `failures`. `404 {error}` before any run |
| `GET /api/v1/eval/runs?limit=` | `{items}`, newest first: each run without its questions. `limit` 1..100 (20); `400 {errors}` otherwise |

### Lifecycle

`/api/v1/lifecycle` reports and runs the data lifecycle (#33,
[ADR-0014](/adr/0014-data-lifecycle)). Reading needs `graph:read`; the two `POST`s need
`graph:write` and `graph:admin`, and are refused on a read-only instance.

| Request | Result |
| --- | --- |
| `GET /api/v1/lifecycle` | `{registryVersion, migrations, versioning, archive, connectors}`: what the lifecycle page shows |
| `GET /api/v1/lifecycle/migrations` | `{registryVersion, dbVersion, mode, upToDate, pending, applied}` |
| `POST /api/v1/lifecycle/migrations/apply` | Applies every pending migration in order: `{applied, dbVersion}`, or `409` naming the one that failed (and rolled back) or the file whose checksum changed |
| `POST /api/v1/lifecycle/archive?dryRun=true` | Counts what the archive would take: `{dryRun: true, mode, cutoff, wouldArchive}`. Allowed with archival off |
| `POST /api/v1/lifecycle/archive` | Runs it in its configured mode; `409 {error: "archival is disabled", setting}` while it is off. An `export` or `purge` adds `archived`, `purged` (purge only), `file` and `syncRunId` |
| `GET /api/v1/lifecycle/history?nodeId=Type:key` | `{nodeId, current, versions}`: the node's validity and values, and its earlier versions newest first; `404` for no such node |

`NodeVersion` and `OntologyMigration` are written only by the lifecycle: a write to either through
`/api/v1/nodes` is refused and points here.

## GraphQL

`POST /graphql` serves the schema in `backend/src/main/resources/graphql/schema.graphqls`, with
GraphiQL at `/graphiql` for trying queries. It is the pre-registry surface: queries `repository`,
`repositories`, `cloudResourcesForRepo`, `dependenciesForRepo`, `dependentsForRepo`,
`deploymentsForRepo`, `teamForRepo`, `pipelinesForRepo`, `impactAnalysis` (deprecated) and
`auditEventsForRepo`, and mutations `registerRepository`, `deleteRepository`, `linkRepoToTeam`,
`linkRepoToCloudResource` and `addRepoDependency`. Those cover repositories and their immediate
neighbours only; the generic node and edge operations are available through REST. `impact(nodeId,
depth, minConfidence, direction)` and `whyDeploymentFailed(id)` answer as their REST counterparts
do, and return the generated `<Type>Node` types from `schema.generated.graphqls`, provenance
included, so select fields with `... on RepositoryNode { url }`. `changeImpact(input: {repositoryKey,
paths, sha, depth, limit})` answers as `POST /api/v1/impact` does, and `contextPack(input: {startId,
template, budget, asOf})` as `POST /api/v1/context-pack` does. `node(id, asOf)` and
`edges(nodeId, direction, edgeType, asOf)` read any node and its relationships, now or as of an
instant, as `GET /api/v1/nodes` and `GET /api/v1/edges` do, and every `Provenance` has `stale`
(#93).

## Read-only instances

An instance started with `sdlc.read-only=true` (environment variable `SDLC_READ_ONLY=true`) refuses
every write, whoever signs in. An instance with no identity provider must run this way, and does not
start otherwise: that is the anonymous read-only mode ([Authentication](/guide/auth#without-an-identity-provider-the-anonymous-read-only-mode)),
where every read needs no token and nothing can be written by nobody. The dogfood instance runs it.

- Every request other than `GET`, `HEAD` and `OPTIONS` is refused with
  `403 {"error": "this instance is read-only"}`, on every path. The refusal is deny-by-default: a
  write endpoint added later is refused until it is deliberately allowed. Two are allowed today:
  `POST /api/v1/ingest/deployment`, where the deploy pipeline reports what it deployed, and
  `POST /api/v1/ingest/seed`, where the dogfood seed records this repository. Both have their own
  bearer token and refuse anyone without it ([Adapters](/guide/adapters#self-ingestion-deployments-from-the-pipeline)).
- `POST /api/v1/impact` and `POST /api/v1/context-pack` are answered: each is a query whose input is
  a body, and neither writes anything.
- `POST /graphql` is answered only when the document can be parsed and contains no mutation. A
  document that carries a mutation anywhere, whichever operation it names, is refused, and so is
  one that cannot be parsed or is larger than 256 KB.
- GraphiQL is not served (`/graphiql` returns 404), and WebSocket upgrades are refused.

The web interface still browses. Without a login it offers no way to create, edit or delete; signed
in to a read-only instance, those fail with the refusal above. **Re-run** on the sync runs page is
disabled either way. This is a posture, not access control: who may do what is decided by
[scopes](/guide/auth#scopes).

## What an instance is running

`GET /actuator/info` answers with a `deployment` block, so a person or a pipeline can ask a running
instance what it is before trusting it:

```json
{
  "deployment": {
    "commit": "0bfe55cc6c3c2ad984aeae0183e5423149acbdd8",
    "version": "0.0.1-SNAPSHOT",
    "ontologyVersion": "1.0.0",
    "profile": "docker",
    "readOnly": true
  }
}
```

`commit` is the full SHA the image was built from, stamped by the image build (`SDLC_COMMIT`); an
image built without it says `unknown`. The dogfood deploy compares it with the commit it meant to
deploy and fails if they differ.

## The Neo4j browser

The graph lives in Neo4j, and the browser at `http://localhost:7474` (user `neo4j`, password
`password` in the local stack) can query it directly. Node labels are the registry type names,
every node has a `key`, and provenance is stored flattened as `prov_`-prefixed properties. Reading
this way is fine; writing through Cypher bypasses the registry validation and identity derivation,
so anything written that way may not be what the API expects to find.
