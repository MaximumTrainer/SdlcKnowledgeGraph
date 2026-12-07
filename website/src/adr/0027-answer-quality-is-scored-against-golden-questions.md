<!-- GENERATED FROM docs/adr/0027-answer-quality-is-scored-against-golden-questions.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# ADR-0027: Answer quality is scored against golden questions

## Status

Accepted. Implemented by [#32](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/32). Builds on
[ADR-0021](/adr/0021-mcp-server-and-persisted-queries-in-the-api) (the persisted queries the harness
asks), [ADR-0020](/adr/0020-one-authorisation-policy-evaluated-in-process) (the policy every answer
passes through) and [ADR-0026](/adr/0026-agents-record-what-they-did-in-a-decision-ledger) (whose
replay evaluation waits on a runner like this one).

## Context

Agents act on what the graph answers: the blast radius of a change, who owns a repository, why a
deployment failed. The unit, acceptance and contract suites prove the code does what it was written
to do; none of them says whether the answers are right, and none would notice a connector change, a
link rule or an ontology edit that quietly drops an owner from `whoOwns` or adds a stranger to
`blastRadius`. #32 asks for a harness that scores the persisted queries against golden questions,
fails CI when they regress, and publishes the scores for people and dashboards.

## Decision

### Golden questions and fixtures live under `eval/`

- `eval/fixtures/<scenario>.yaml` states nodes and relationships with their provenance (source,
  confidence, inferred, observedAt). The harness writes them through `GraphStore`, never through a
  connector, so what is seeded is exactly what the file says, stamped at a fixed instant.
- `eval/questions/<id>.yaml` names a persisted query, its variables, the fixtures it is asked of, the
  node ids a correct answer holds, the relationships it holds where they matter, the nodes it must
  never hold, and the subject that asks. A question's id is its file's name.
- `eval/thresholds.yaml` sets each query type's floors and the p95 latency ceiling (1500 ms);
  `eval/baseline.json` holds the last accepted scores.

The set has 25 questions: findNode 5, whoOwns 5, blastRadius 8 (three over low-confidence inferred
edges), whyDeployFailed 5 and nodeNeighbourhood 2, across GitHub, AWS, Azure, ServiceNow and the
deployment chain. `GoldenSetTest` in the unit suite checks the set itself: every question names a
persisted query and fixtures that exist, every expected node and relationship is in a fixture, and
every threshold names a known metric.

### The harness asks the API as an agent would

`EvalRunner` seeds each group of questions that share fixtures, registers the service principals the
questions ask as, and asks each question once to warm the path, then once timed. An agent or a
service asks the agent query API (`POST /graphql/agent` with the persisted query's id); a person asks
`/graphql` with the same document, since `agents.api` refuses people. The answer passes through the
real security chain and the in-process policy, so a question asked as a `viewer` scores what a viewer
is shown.

### Scoring

- Node precision, recall and F1 over node ids. Nothing returned scores precision 1.0, nothing
  expected recall 1.0.
- Edge precision, recall and F1 over `(type, from, to)` triples, only where a question names its
  edges. A path step named by its inverse (`OWNED_BY_REPO`) is put back in its stored form
  (`OWNS_RESOURCE` the other way) before matching, from the ontology registry's inverse names.
- Weighted recall: the confidence the answer gave each expected node it returned (1.0 where it gave
  none), summed over the number expected, so a node found only over a doubtful path counts for less.
- A forbidden node returned fails its question whatever it scored.
- A query type's and the run's scores are macro averages over their questions; latency is the p95 by
  nearest rank.

`ThresholdEvaluator` fails a question below its floors (the type's, overridden by its own) and a
type below its floors or above the latency ceiling; `BaselineComparator` fails a type, or the run
overall, whose score fell more than 0.02 below the baseline.

### Where it runs

`./gradlew evalTest` is its own suite, outside `check`, so the backend job keeps its time; CI runs it
in an `eval` job after the backend job, writes `report.md` to the job summary, uploads both reports,
and comments the report on a same-repository pull request, editing one comment per pull request. The
baseline is rewritten only by `./gradlew updateEvalBaseline`, and only from a run that passed, so a
lower baseline is a reviewed change to a committed file.

### Published runs

A run is published as an `EvalRun` meta node (ontology 1.15.0): when it ran, the git SHA, ontology
version and policy revision it evaluated, whether it passed, its scores overall and per type, and the
whole report. `GET /api/v1/eval/latest` and `GET /api/v1/eval/runs` serve them to any reader, since
the reports name fixture nodes rather than the graph's own; `/admin/eval` shows the overall F1, each
type with its trend, and each question with what its answer missed and added; and
`sdlc_eval_score{type, metric}` exposes the latest run's scores to Prometheus, its `type` label
bounded to the persisted queries and `overall`. No authorisation rule changed: `/api/v1/eval` is a
filtered read like the other unlabelled reads, and the policy revision stays `sdlc-authz-1.4.0`.

### Defaults where the issue left a choice

| #32 asked | What was built | Why |
| --- | --- | --- |
| Harness code in `src/evalTest` | `src/evalHarness`, compiled into `test`, `acceptanceTest` and `evalTest` | The scorer and loaders are unit tested, and the acceptance feature drives the same runner |
| Expectations by node key | By node id, `Type:key`; a fixture edge's ends may be a unique key | A key alone is not unique across types |
| Questions asked as `agent-reader` by default | An unroled agent, `eval-agent` | `agent-reader` is refused the unfiltered queries (blastRadius, whoOwns, whyDeployFailed) |
| An OPA container for policy questions | The policy as the application runs it, in-process | ADR-0020: there is no OPA server to stand up |
| A question over an `ApiKey` | Questions over a `ServicePrincipal`, asked as a viewer and as an `agent-reader` | There is no `ApiKey` type; `ServicePrincipal` is the restricted type a reader must not see |
| `EvalSuiteGradleTest` running Gradle | `EvalRunnerTest` (a red question fails the run) and the CI job | Running Gradle inside a test doubles the build's time for the same assertion |
| Publish to the dogfood instance | In-process from `evalTest`, `-Deval.publish=true`, through `EvalRunUseCase` | There is no write endpoint, and the dogfood instance is read-only |
| Regression per question | Per query type and overall | A single question moving by one node swings 0.2 or more; the type's average is what the floors hold |
| Latency in the baseline | Not baselined, only held to the ceiling | Runner timings vary between machines more than the 0.02 tolerance |
| whyDeployFailed's reasons scored | As `reason:<KIND>` pseudo-nodes | A reason is not a node, but missing one is as wrong as missing a node |
| The query API's rate limit | Raised for `evalTest` only | The harness asks 50 questions in seconds, which is not what the limit protects against |

### Deferred

- Replay evaluation and the `suspect` flag from ADR-0026 (#78 FR7): replaying a decision's citations
  needs the graph as it was when the decision was made, which the harness's seeded fixtures are not.
  The runner and scorer can be reused once a time-travel read exists.
- Publishing from CI to a running instance: it needs an authenticated write endpoint for runs.
- Questions over the MCP tools and context packs: they wrap the same persisted queries.

## Consequences

- A change that drops an owner, adds a stranger to a blast radius or leaks a restricted node fails
  CI with the question, the metric and the nodes named.
- Adding a query type means adding its questions, its floors and an extraction in `AnswerExtractor`.
- The golden set is small and hand-written; scores of 1.0 mean the graph answers these questions
  right, not every question. Each fixed defect should add the question that would have caught it.
- The baseline only moves down through a reviewed commit, and only from a run that passed.
