<!-- GENERATED FROM docs/adr/ - DO NOT EDIT. Run `npm --prefix website run generate`. -->


# Architecture decisions

Why things are the way they are, and what was rejected. Superseding a decision means a new
record, not an edit to the old one.

| Number | Decision | Status |
| --- | --- | --- |
| [0001](./0001-lefthook-git-hooks) | Use lefthook for git-hook gates | Accepted |
| [0002](./0002-testcontainers-cucumber-acceptance) | Acceptance tests with Cucumber against a Testcontainers Neo4j | Accepted |
| [0003](./0003-hybrid-ontology-registry) | A hybrid ontology, with a registry as the source of truth | Accepted |
| [0004](./0004-pact-folder-no-broker) | Verify Pact contracts from a folder, without a broker | Accepted |
| [0005](./0005-auth-oidc-github-first) | OIDC-based identity, with GitHub as the first provider | Accepted, amended by [#114]( |
| [0006](./0006-website-generated-from-sources) | The website is generated from repository sources | Accepted |
| [0007](./0007-commit-guards) | Guard the commit against what cannot be undone | Accepted |
| [0008](./0008-dependency-updates) | Dependency updates arrive continuously, and the toolchain tracks supported majors | Accepted |
| [0009](./0009-branch-protection) | `main` is protected on the server, and the rule applies to everyone | Accepted |
| [0010](./0010-dogfood-on-fly-io) | The dogfood instance runs on fly.io | Accepted |
| [0011](./0011-impact-scoring-versioned-and-deterministic) | Impact scoring is versioned and deterministic | Accepted |
| [0012](./0012-external-work-items-are-references-not-copies) | External work items are references, not copies | Accepted |
| [0013](./0013-provider-id-is-an-alias-not-the-key) | Provider id is an alias, not the key | Accepted |
| [0014](./0014-data-lifecycle) | The data lifecycle: versions, retirement, archival and ontology migrations | Accepted |
| [0015](./0015-merging-nodes-retires-with-a-pointer) | Merging two nodes retires one with a pointer to the other | Accepted |
| [0016](./0016-context-pack-templates-are-registry-data) | Context pack templates are registry data, walked within a budget | Accepted |
| [0017](./0017-github-connector-resolves-by-what-repositories-publish) | The GitHub connector resolves by what repositories publish, and counts what it changed | Accepted |
| [0018](./0018-ci-deployments-read-from-github-actions) | CI deployments are read from GitHub Actions by the connector the pipeline reports to | Accepted |
| [0019](./0019-link-resolution-writes-only-what-it-can-explain) | Link resolution writes only what it can explain, and keeps to a person's decision | Accepted |
| [0020](./0020-one-authorisation-policy-evaluated-in-process) | One authorisation policy, in Rego, evaluated inside the API | Accepted |
| [0021](./0021-mcp-server-and-persisted-queries-in-the-api) | The MCP server and the agent query API live in the API, and ask it over loopback | Accepted |
| [0022](./0022-context-packs-are-rendered-to-a-budget-by-rules) | Context packs are cut to a budget and written by rules, on the #96 endpoint | Accepted |
| [0023](./0023-the-change-feed-is-logged-in-the-write-transaction) | The change feed is a log written in the write's own transaction | Accepted |
| [0024](./0024-derived-lifecycle-events-are-published-by-the-graph) | Derived lifecycle events are published by the graph, not recomputed by consumers | Accepted |
| [0025](./0025-agents-propose-facts-and-people-decide) | Agents propose facts, and people decide them | Accepted |
| [0026](./0026-agents-record-what-they-did-in-a-decision-ledger) | Agents record what they did in a decision ledger | Accepted |
| [0027](./0027-answer-quality-is-scored-against-golden-questions) | Answer quality is scored against golden questions | Accepted |
