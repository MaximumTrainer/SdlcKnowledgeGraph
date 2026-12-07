<!-- GENERATED FROM docs/api/openapi.json - DO NOT EDIT. Run `npm --prefix website run generate`. -->


# REST API reference

Generated from the OpenAPI document the application serves. A running instance offers the same
thing interactively at `/swagger-ui.html`.

| Method | Path | Summary | Responses |
| --- | --- | --- | --- |
| `GET` | `/api/v1/agent-runs` | The runs, newest first, filtered by agent, status and start | 200 |
| `POST` | `/api/v1/agent-runs` | Start a run | 200 |
| `GET` | `/api/v1/agent-runs/{id}` | One run with its decisions, their citations and their outcomes | 200 |
| `POST` | `/api/v1/agent-runs/{id}/consulted` | Record node ids a query elsewhere answered as consulted by the run | 200 |
| `POST` | `/api/v1/agent-runs/{id}/decisions` | Record a decision in a run | 200 |
| `POST` | `/api/v1/agent-runs/{id}/finish` | Finish a run, once | 200 |
| `GET` | `/api/v1/agent/queries` | List the persisted GraphQL queries an agent may run, with their ids and variables | 200 |
| `GET` | `/api/v1/changes` | A page of the graph's changes after a cursor | 200 |
| `GET` | `/api/v1/changes/stream` | Follow the graph's changes as Server-Sent Events | 200 |
| `GET` | `/api/v1/connectors` | List every connector, with its state, last run and freshness | 200 |
| `GET` | `/api/v1/connectors/{name}` | One connector, its descriptor and what the graph remembers about it | 200 |
| `GET` | `/api/v1/connectors/{name}/health` | Whether the source system is reachable now | 200 |
| `GET` | `/api/v1/connectors/{name}/runs` | This connector's runs, newest first | 200 |
| `POST` | `/api/v1/connectors/{name}/sync` | Ask a connector to sync now | 200 |
| `POST` | `/api/v1/context-pack` | Context pack: the bounded subgraph a task needs, cut to a budget and written for a prompt | 200 |
| `GET` | `/api/v1/deployments/work-items` | What a deployment carries: the changes its artifacts contain and the work items they implement | 200 |
| `DELETE` | `/api/v1/edges` | Remove a relationship, addressed by its exact triple | 200 |
| `GET` | `/api/v1/edges` | Every relationship touching a node, under the name this end sees, now or as of an instant (#93) | 200 |
| `POST` | `/api/v1/edges` | State a relationship between two existing nodes, as manual or as a source the caller's scopes allow | 200 |
| `GET` | `/api/v1/eval/latest` | The latest published evaluation report | 200 |
| `GET` | `/api/v1/eval/runs` | The published evaluation runs, newest first | 200 |
| `GET` | `/api/v1/freshness` | Each source's last successful sync and its lag against the source's freshness window | 200 |
| `GET` | `/api/v1/graph/agent-activity` | The decisions that acted on or cited a node, newest first | 200 |
| `GET` | `/api/v1/graph/cloud-resources` | Cloud resources owned by a repository | 200 |
| `GET` | `/api/v1/graph/dependencies` | Repositories this repository depends on | 200 |
| `GET` | `/api/v1/graph/dependents` | Repositories that depend on this repository | 200 |
| `GET` | `/api/v1/graph/deployments` | Deployments of artifacts built from a repository | 200 |
| `GET` | `/api/v1/graph/impact` | Blast radius: every node a change reaches, with the path, distance and confidence that explain it | 200 |
| `GET` | `/api/v1/graph/neighbourhood` | A bounded neighbourhood of a node, ready to draw: labelled nodes and the edges between them | 200 |
| `GET` | `/api/v1/graph/owners` | Who owns a node: its own OWNED_BY, or the owners of what it inherits ownership from | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/audit` | Get audit trail for a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/cloud-resources` | Get cloud resources deployed by a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/dependencies` | Get upstream dependencies of a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/dependents` | Get downstream dependents of a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/deployments` | Get all deployments from a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/impact` | Impact analysis: what is affected if this repo breaks. Deprecated: use /api/v1/graph/impact | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/pipelines` | Get pipelines for a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/servicenow` | Get the ServiceNow CI item linked to a repository | 200 |
| `GET` | `/api/v1/graph/repositories/{repoId}/team` | Get the owning team for a repository | 200 |
| `GET` | `/api/v1/graph/why-failed` | Why a deployment failed: its lineage, the last success before it and the dependencies deployed since | 200 |
| `POST` | `/api/v1/impact` | Impact of a change: what a change to a repository reaches, ranked, with owners and a citation per hit | 200 |
| `POST` | `/api/v1/ingest/deployment` | Record a deployment reported by the deploy pipeline | 200 |
| `POST` | `/api/v1/ingest/seed` | Record repositories, teams, pipelines and dependencies read by the dogfood seed | 200 |
| `GET` | `/api/v1/lifecycle` | The lifecycle at a glance: migrations, versioning, the archive, each connector's rules | 200 |
| `POST` | `/api/v1/lifecycle/archive` | Rehearse the archive, or run it as configured | 200 |
| `GET` | `/api/v1/lifecycle/history` | A node's current validity and its earlier versions, newest first | 200 |
| `GET` | `/api/v1/lifecycle/migrations` | Which ontology version the graph is on, and the migrations pending and applied | 200 |
| `POST` | `/api/v1/lifecycle/migrations/apply` | Apply every pending ontology migration, in order, each in its own transaction | 200 |
| `GET` | `/api/v1/links/candidates` | List candidate links, strongest first; the open ones unless asked | 200 |
| `POST` | `/api/v1/links/candidates/{id}/accept` | Accept a candidate: it becomes a manual OWNS_RESOURCE | 200 |
| `POST` | `/api/v1/links/candidates/{id}/reject` | Reject a candidate: it is not proposed again on the same evidence | 200 |
| `DELETE` | `/api/v1/links/manual` | Close a manual link; the edge keeps its history with validTo set | 200 |
| `POST` | `/api/v1/links/manual` | State that a repository owns a cloud resource | 200 |
| `POST` | `/api/v1/links/resolve` | Start a link resolution, of every resource or of a scope, as a sync run of link-engine | 200 |
| `GET` | `/api/v1/nodes/{type}` | List nodes of a type, in key order | 200 |
| `POST` | `/api/v1/nodes/{type}` | Create a node of a declared type, with a server-derived identity, as manual or a permitted source | 200 |
| `DELETE` | `/api/v1/nodes/{type}/by-key` | Delete a node addressed by its key as a query parameter (#85) | 200 |
| `GET` | `/api/v1/nodes/{type}/by-key` | Get one node by its key as a query parameter, for a key no path can carry, like a URI (#85) | 200 |
| `PUT` | `/api/v1/nodes/{type}/by-key` | Replace the properties of a node addressed by its key as a query parameter (#85) | 200 |
| `POST` | `/api/v1/nodes/{type}/by-key/merge` | Merge the node at a key no path can carry into another of its type (#98); needs graph:admin | 200 |
| `DELETE` | `/api/v1/nodes/{type}/{key}` | Delete a node, refusing while it still has relationships | 200 |
| `GET` | `/api/v1/nodes/{type}/{key}` | Get one node by its derived key or its full id, now or as of an instant (#93) | 200 |
| `POST` | `/api/v1/nodes/{type}/{key}` | Merge a node into another of its type: POST /{type}/{key}/merge (#98); needs graph:admin | 200 |
| `PUT` | `/api/v1/nodes/{type}/{key}` | Replace a node's properties, keeping its identity; provenance.validTo closes it (#93) | 200 |
| `GET` | `/api/v1/ontology` | The whole ontology: node types, edge types and their inverses | 200, 400 |
| `GET` | `/api/v1/ontology/context.jsonld` | The ontology as a JSON-LD context (#79) | 200 |
| `GET` | `/api/v1/ontology/nodes/{type}` | A single node type | 200 |
| `GET` | `/api/v1/policy` | The authorisation policy in force: its revision, engine and fail mode | 200 |
| `POST` | `/api/v1/policy/evaluate` | Whether the agent-actions policy lets the caller take an action on the graph facts it cites | 200 |
| `POST` | `/api/v1/policy/explain` | What the policy decides for the caller doing an action to a node type or node, by which rule and why | 200 |
| `GET` | `/api/v1/proposals` | The queue, in the order proposals were made | 200 |
| `POST` | `/api/v1/proposals` | Propose a node or relationship for review | 200 |
| `GET` | `/api/v1/proposals/{id}` | One proposal | 200 |
| `POST` | `/api/v1/proposals/{id}/accept` | Accept a proposal, writing its fact as the decider's own word | 200 |
| `POST` | `/api/v1/proposals/{id}/reject` | Reject a proposal, with a reason | 200 |
| `GET` | `/api/v1/repositories` | List all registered repositories, or find the one a git remote resolves to, before or after a rename | 200 |
| `POST` | `/api/v1/repositories` | Register a repository in the graph | 200 |
| `GET` | `/api/v1/repositories/by-key` | Find a repository by its canonical key, in any remote notation | 200 |
| `GET` | `/api/v1/repositories/by-provider/{provider}/{providerId}` | Find a repository by the id its provider gives it, such as GitHub's repository id | 200 |
| `DELETE` | `/api/v1/repositories/{id}` | Delete a repository from the graph | 200 |
| `GET` | `/api/v1/repositories/{id}` | Get a repository by ID | 200 |
| `POST` | `/api/v1/repositories/{repoId}/cloud-resources/{resourceId}` | Link repository to a cloud resource | 200 |
| `POST` | `/api/v1/repositories/{repoId}/dependencies/{depRepoId}` | Add a dependency between repositories | 200 |
| `POST` | `/api/v1/repositories/{repoId}/pipelines/{pipelineId}` | Link repository to a pipeline | 200 |
| `POST` | `/api/v1/repositories/{repoId}/servicenow/{ciId}` | Link repository to a ServiceNow CI item | 200 |
| `POST` | `/api/v1/repositories/{repoId}/teams/{teamId}` | Link repository to a team | 200 |
| `GET` | `/api/v1/resolve` | Resolve an identifier in any form a system writes it to the one node it names | 200 |
| `GET` | `/api/v1/search` | Search nodes by part of their name or key, nearest match first | 200 |
| `GET` | `/api/v1/service-principals` | List every registration, deregistered ones with their validTo | 200 |
| `POST` | `/api/v1/service-principals` | Register an identity provider client as a service principal owned by a team (users only) | 200 |
| `DELETE` | `/api/v1/service-principals/{name}` | Deregister a service principal: sets its validTo and keeps the record (users only) | 200 |
| `GET` | `/api/v1/subscriptions` | The caller's subscriptions; an administrator's are everyone's | 200 |
| `POST` | `/api/v1/subscriptions` | Subscribe a webhook to the change feed | 200 |
| `DELETE` | `/api/v1/subscriptions/{id}` | Remove a subscription | 200 |
| `GET` | `/api/v1/subscriptions/{id}/deliveries` | A subscription's recent delivery attempts, newest first | 200 |
| `GET` | `/api/v1/sync-runs` | List sync runs, newest first, filtered by connector, status and start time | 200 |
| `GET` | `/api/v1/sync-runs/{id}` | One sync run in full, with its whole error and details | 200 |
| `POST` | `/api/v1/webhooks/{name}` | Accept a signed webhook from a source system | 200 |
| `GET` | `/api/v1/work-items/deployments` | Where a work item is live: every deployment of an artifact containing a change that implements it | 200 |
| `GET` | `/api/v1/work-items/status` | A work item's state in each environment: live, regressed, never_deployed or unknown | 200 |
| `POST` | `/graphql/agent` | Run a persisted GraphQL query, by its id or name, as an agent | 200 |
