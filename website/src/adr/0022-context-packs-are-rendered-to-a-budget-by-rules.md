<!-- GENERATED FROM docs/adr/0022-context-packs-are-rendered-to-a-budget-by-rules.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0022: Context packs are cut to a budget and written by rules, on the #96 endpoint

## Status

Accepted. Implemented by [#79](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/79). Extends
[ADR-0016](/adr/0016-context-pack-templates-are-registry-data) (the #96 context pack) and
[ADR-0021](/adr/0021-mcp-server-and-persisted-queries-in-the-api) (the MCP `context_pack` tool).

## Context

[#96](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/96) gave an agent a context pack: a registry template walked from one node,
ranked, and cut to a number of nodes, answered as JSON for a program. An agent building a prompt
needs something else:

- a budget of **tokens**, because that is what a prompt runs out of;
- the most relevant facts **first**, around one node or several;
- text a model reads well, with an **id on every fact** it can quote;
- the **same bytes** for the same question, so two agents see the same picture and an evaluation
  ([#32](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/32)) can score what the agent was given.

[#79](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/79) asks for that. Its text names a new endpoint, `POST /api/v1/context-packs`.
The owner asked for it to extend #96's endpoint instead, so there is one context pack, not two.

## Decision

### One endpoint, two ways to choose a pack

`POST /api/v1/context-pack` takes either #96's body, a `startId` and a `template`, or #79's body, 1
to 10 `anchors`. A body that names both is refused (`400`, field `anchors`). An anchor is a node id,
or any identifier `GET /api/v1/resolve` reads. An anchor that resolves to nothing is a `404` that
names every one missing.

Around anchors, the candidates are the union of each anchor's neighbourhood within `depth` hops (1
to 3, default 2). The walk follows `direction` (`both`, `out` or `in`) along `edgeTypes`, reaching
`nodeTypes`. With `includeImpact`, the nodes a change to each anchor reaches (#21) are added. When
no node types are named, the registry's own bookkeeping types are left out, as the graph view leaves
them. The walk stops after `contextpack.candidate-limit` (5 000) nodes, keeps the nearest, and says
so in the manifest (`truncatedCandidates`).

The `budget` is #96's bare number of nodes, or an object `{maxTokens, maxBytes, maxNodes}` naming
at least one. Tokens and bytes are of the rendered body. `maxNodes` counts the nodes beside the
anchors, as #96 counts them beside its start. `maxTokens` above `contextpack.max-tokens` (8 000) or
`maxBytes` above `contextpack.max-bytes` (64 KiB) is refused, naming the field.

`format` is `markdown`, `jsonld` or `json`. **Over REST the default is `json`**, which is #96's
answer, so a #96 caller reads what it read before. #79 asked for Markdown by default. The MCP tool
does default to Markdown, because an agent is who asks there.

### The policy decides before the budget

Every candidate is put to the authorisation policy's filter for the caller before anything is ranked
([ADR-0020](/adr/0020-one-authorisation-policy-evaluated-in-process)). A node the caller may not see:

- is never a candidate, so it uses no budget;
- is never a stub;
- is not walked through;
- is counted, and only counted, as `excluded.byPolicy`.

A property the policy redacts is removed before anything is written, and the node lists it under
`redacted`. An anchor the caller may not see is refused as a read of it is (`403 policy denied`).
`/api/v1/context-pack` is now a filtered endpoint in `RouteAuthz`, like the neighbourhood. Before
this change it was refused to a caller not cleared for everything.

### Relevance is a formula, not a model

Around anchors, each candidate is scored:

```text
score = 0.4 · 1/(1 + distance) + 0.3 · confidence + 0.1 · recency + 0.2 · typeWeight[type]
recency = max(0, 1 − ageDays(observedAt) / 365)
```

- `distance` and `confidence` are those of the node's best path from any anchor. Best means the
  shortest, then the most confident.
- `age` is counted to `asOf`, or to now.
- The weights are `contextpack.weights`. The type weights are `contextpack.type-weights`: Team and
  Service 1.0, Repository 0.9, CloudResource 0.8, Deployment and Environment 0.6, Pipeline and
  ConfigurationItem 0.5, Artifact 0.4, any other type 0.3.
- An anchor scores 1.0.

The score is rounded to four places. The order is anchors first, then score descending, then type,
then key, so it is total and does not depend on the order the store answered in.

A template pack keeps #96's order: distance, path confidence, #87's impact score, then id.

A node whose best path is less sure than `minConfidence` is set aside and counted
(`excluded.belowConfidence`). The default is 0.5 around anchors and 0 for a template, as #96 kept
everything its walk reached.

### Packing is first fit, measured on what is written

Nodes are taken in rank order. Each node is measured as the renderer writes it, together with the
edges between it and the nodes already taken. A node that does not fit what is left is skipped, and
a later, smaller one may still fit. The cost of the header and of the "not included" footer is set
aside first. With `include.stubs`, an edge from a packed node to a node left out is then added where
it fits. The stub names the far node and its score. A stub's far node may be one left out by the
budget or by confidence, never one the policy hid.

The whole body is then written and measured again. The header states what the body used, and a
count that gains a digit can move the total, so the body is rewritten until the stated figures
match the measured ones (at most four times). While the body is over budget, the last node taken is
put back. **A pack is never over its budget**, unless its header alone is.

### One citation id per fact, numbered as written

Nodes are `n1`, `n2`, ... in pack order. Edges are `e1`, `e2`, ... in the order they are written:

1. under each node, the edges it leaves, by the position of the node they reach, then by type;
2. then that node's stubs.

The manifest's `citations` maps each id to the node id, or to the edge's id and its
`(from, type, to)` triple. The ids are stable for one request on one graph state. They are not a
global identity: the graph's own ids are, and the manifest gives them.

### Three renderings

- **Markdown**, in the shape #79 fixes: a header, a `## [nN] Type key` heading per node, its
  properties on one line, `- prov: src conf=x.xx [inferred] seen=YYYY-MM-DD`, any redacted
  properties, each edge as `- [eN] TYPE{props} → [nM] Type key (conf=.., src=..)`, then
  `## Not included`.
  - `include.properties` shows no properties (`identity`), the identity properties and up to four
    more (`summary`), or every property (`all`).
  - A value is cut at 120 characters. An array shows its first five elements and how many more it
    held.
  - With `include.retired` and no `asOf`, edges and nodes that have ended are read too, and marked
    `retired YYYY-MM-DD`.
- **JSON-LD**: the ontology as a JSON-LD context, cut to the types and edges the pack uses. Every
  term is under the vocabulary `urn:sdlc:` (prefix `sdlc`), so a node is
  `sdlc:Repository:github.com/acme/payments`. Edges are properties of the node they leave, whose
  values are node ids. The manifest is `sdlc:manifest`. The whole context, with each inverse as
  `@reverse`, is served at `GET /api/v1/ontology/context.jsonld`, public and cacheable like the
  ontology. The vocabulary is a URN rather than a URL because nothing is published at it.
- **JSON**: #96's answer, field for field, with `cite`, `anchor`, `relevance` and `redacted` added
  to each node, `cite` to each edge, `stubs` when asked for, and the manifest. A pack around anchors
  lists them in `anchors` and holds them in `nodes`. A template pack keeps its `start` apart. Edges
  are listed in citation order.

### The manifest, and what is kept out of the body

The manifest says:

- how many candidates there were;
- what was included (nodes, edges and stubs);
- what was excluded: below confidence, by policy, and over budget (the best 20 by score, and the
  count);
- whether the walk was truncated;
- the budget asked for, what was used (nodes, tokens and bytes), and which estimator measured it;
- `asOf`, the policy's revision, and the citations.

The body of a `json` or `jsonld` pack holds it inline.

`freshness` (each source's lag in seconds), `generatedAt`, and `packHash` (the SHA-256 of the body)
change with the moment rather than the graph. They travel only in the `X-Sdlc-Context-Manifest`
header, as base64 JSON. So **the same request on the same graph state, for the same caller, is the
same bytes** (FR8). The JSON rendering keeps #96's per-fact `stale` flag, which is judged against
the clock, so a JSON body can change when a fact ages past its source's freshness window. The
Markdown and JSON-LD bodies hold nothing that depends on the moment.

A header has to fit the server's and the proxy's limits, and a pack's citations grow with its
budget. So the header of a `json` or `jsonld` pack leaves the citations to the body, which already
holds them. A Markdown pack's header carries them while the encoded header is at most 32 KiB;
past that it drops them and says `citationsOmitted: true`, and the caller asks again for `json` to
read them. Tomcat's response-header limit is raised to 48 KB and nginx's proxy buffers to 64 KiB so
that a header at the cap still passes.

`ContextPackGoldenTest` renders seven packs from one fixture graph and compares them byte for byte
with `eval/golden/context-packs/*`. A change to a renderer, the ranking or the estimator must update
them in the same change: `./gradlew test --tests '*ContextPackGoldenTest' -DupdateGolden=true`.

### Tokens are estimated without a tokenizer by default

`TokenEstimator` is a port. The default, `HeuristicTokenEstimator`, needs no dependency. Each line
costs its characters over three, rounded up and at least one, and a Markdown heading costs two more.

#79 suggested four characters a token. On the golden packs, four undercounts cl100k_base by 16 to 27
%, outside the 15 % the issue allows. A pack is not English prose: ids, keys, URLs and `conf=0.95`
split into short tokens. Three characters a token is within the 15 %:

| Golden pack | cl100k_base | Characters / 3 | Characters / 4 |
| --- | ---: | ---: | ---: |
| `payments.md` | 615 | 594 (−3.4 %) | 453 (−26.3 %) |
| `payments-as-of.md` | 725 | 691 (−4.7 %) | 526 (−27.4 %) |
| `payments-change-impact.md` | 427 | 415 (−2.8 %) | 316 (−26.0 %) |
| `payments-identity.md` | 210 | 221 (+5.2 %) | 171 (−18.6 %) |
| `payments-stubs.md` | 436 | 431 (−1.1 %) | 328 (−24.8 %) |
| `payments.jsonld` | 1 155 | 1 262 (+9.3 %) | 947 (−18.0 %) |
| `payments.json` | 2 557 | 2 859 (+11.8 %) | 2 145 (−16.1 %) |

`HeuristicTokenEstimatorTest` counts every golden pack exactly with JTokkit (cl100k_base) and fails
when the estimate is more than 15 % off.

`contextpack.tokenizer=cl100k` counts exactly with JTokkit (`com.knuddels:jtokkit:1.1.0`). The
dependency is `compileOnly`, and on the test classpath for the calibration, so the shipped jar does
not carry it. A deployment that sets `cl100k` must add JTokkit to the classpath. Without it, the API
refuses to start rather than quietly counting another way. The manifest names the estimator used.

### MCP

The `context_pack` tool passes its arguments through to `POST /api/v1/context-pack` with `format`
set to `markdown` unless another is named, and a budget of 2 000 tokens when none is given. No
argument is required on its own. A Markdown or JSON-LD pack is answered as two text blocks: the pack
as written, then its manifest as JSON (from the header). The structured result is
`{result: {manifest}, citations}`, and the citations are the manifest's. A `json` pack is answered as
any JSON tool answers, with its manifest inside it. `find_node`'s result carries a `hint` to call
`context_pack` with the ids it found.

### Limits and metrics

A pack over REST is held to the agent rate limit for an agent or anonymous caller
(`context-pack:<kind>:<id>`, `429 {error: rate_limited, retryAfterSeconds}` with `Retry-After`). A
person or a service is not limited here, as on the rest of the REST API.

The metrics are:

- `sdlc_context_packs_total{format}`;
- `sdlc_context_pack_tokens`, a distribution summary;
- `sdlc_context_pack_excluded_total{reason}`, where the reason is `below_confidence`, `policy` or
  `budget`.

`ImpactPerformanceIT` times a pack at depth 2 and 4 000 tokens on its 10 000-node graph, against a
ceiling of four times the issue's 800 ms target, as it does for the blast radius.

## Where the issue and the owner differed, and what was chosen

| #79 asked | What was built | Why |
| --- | --- | --- |
| A new `POST /api/v1/context-packs` | The #96 endpoint, extended | The owner asked for one context pack, not two |
| Markdown by default | JSON by default over REST, Markdown over MCP | A #96 caller keeps its answer |
| `direction: downstream \| upstream` | `out \| in \| both` | The neighbourhood's existing words (`direction` on `/graph/neighbourhood`) |
| `chars / 4` | `chars / 3` | Four is 16 to 27 % under cl100k_base on the golden packs, outside the issue's 15 % |
| An acceptance budget of 120 tokens | 200 tokens | With an honest estimate, 120 holds less than the anchor and its owner |
| `[nN]` added to a run's `consulted[]` (#78) | Built with #78 ([ADR-0026](/adr/0026-agents-record-what-they-did-in-a-decision-ledger)) | A pack asked for inside a run records the node ids its citations stand for |
| A short in-memory TTL cache | Not built | Packs are per caller; a cache is an optimisation to add when the p95 needs it |
| The full manifest in the `X-Sdlc-Context-Manifest` header | Citations in the body for `json` and `jsonld`, and in a Markdown header up to 32 KiB | A large pack's citations overflow the server's and the proxy's header limits |

## Consequences

- An agent can ask for exactly as much context as its prompt has room for, cite every fact by an id
  the manifest resolves, and get the same bytes as another agent asking the same question.
- A change to a renderer is visible in review as a change to the golden packs.
- The relevance weights are configuration. Changing them changes every pack and every golden file,
  so they should change rarely and on purpose.
- A pack's ids are local to the pack. Anything that must outlive it, such as a decision's citations
  (#78), must record the graph ids the manifest maps them to.
