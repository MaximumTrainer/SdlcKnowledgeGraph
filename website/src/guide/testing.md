<!-- GENERATED FROM docs/TESTING.md - DO NOT EDIT. Run `npm --prefix website run generate`. -->

# Testing and the TDD workflow

Work on this project is done outside-in: the test that describes the behaviour a user asked for is
written before the code that provides it, and it is committed while it still fails.

## The loop

1. **Acceptance test, red.** Copy the Gherkin from the issue into
   `backend/src/acceptanceTest/resources/features/<slug>.feature` and write the missing step
   definitions. If the change is visible in the browser, add `e2e/tests/<slug>.spec.ts` as well.
   Run it, watch it fail for the right reason, and commit it.
2. **Contract or API test, red.** A Pact consumer test in
   `frontend/src/services/__pact__/` if the frontend calls a new endpoint, or a `@WebMvcTest` slice
   if only status codes and shapes are at stake. Commit it.
3. **Unit tests.** Now that the shape of the API is fixed, drive the internals with fast tests that
   need neither Spring nor Docker.
4. **Green.** Write the implementation. Commit when the acceptance test passes.

The pull request template asks for the SHA of each step. That is the evidence the loop was followed,
and it is the thing a reviewer checks first.

Writing the acceptance test after the code is not the same activity. It tends to describe what the
code happens to do rather than what was asked for, and it cannot fail in the way that proves it is
testing anything.

## Suites

Backend suites are separate Gradle test suites, so the fast one can be run on its own in seconds
while the slow ones are left to push and CI.

| Suite | Location | Needs Docker | Runs at |
| --- | --- | --- | --- |
| `test` | `backend/src/test` | no | pre-push, CI |
| `integrationTest` | `backend/src/integrationTest` | yes | pre-push, CI |
| `acceptanceTest` | `backend/src/acceptanceTest` | yes | pre-push, CI |
| `contractTest` | `backend/src/contractTest` | yes | pre-push, CI |
| `evalTest` | `backend/src/evalTest` | yes | CI (`eval` job); not in `check` |

`acceptanceTest` runs three Cucumber suites, each with its own Spring context, because what they
differ in is fixed when the context starts: the main suite (`features/`), which calls the API as a
fixed test principal, the read-only suite (`read-only/`), which runs the anonymous read-only mode
with no identity provider and no token, and the authentication suite (`auth/`), which trusts a
Keycloak in Testcontainers loaded from the development realm in
`backend/src/acceptanceTest/resources/keycloak/`, the same realm the default compose stack imports. Its steps sign in through Keycloak's login form with PKCE, as the web interface does, and
get machine tokens with the client-credentials grant for the realm's confidential clients
(`service-principals.feature`), some of them asking for fewer scopes than the client may hold
(`scopes.feature`).

There is no switch in the application that turns authentication off (#118), so the suites that
exercise the graph rather than the login get a principal from the test source set instead:
`TestPrincipalConfig` (`backend/src/testSupport`) replaces only the JWT decoder, with one that
accepts a single token as a user holding every graph scope, and has `TestRestTemplate` send it. The
real security chain runs unchanged. The main acceptance suite and the Pact provider verification
import it; the integration suite reads only public paths and needs no token, only an issuer name that
is never fetched. The controller slices under `backend/src/test` leave Spring Security out, except
the gate's own: `AuthGateWebTest` covers the 401 and the 403 for an unregistered client,
`ScopeGateWebTest` the 403 for a missing scope, and `AnonymousReadOnlyWebTest` the anonymous
read-only mode.
`ScopePolicyCoverageTest` reads every controller's mappings and fails while a route has no declared
scope requirement.

`backend/src/testSupport/kotlin` holds helpers shared by more than one suite, currently the
Testcontainers Neo4j configuration. It is compiled into `integrationTest`, `acceptanceTest` and
`contractTest`.

Outside the backend there are three more suites, each on `node:test` with no extra framework:

| Suite | Location | Covers | Runs at |
| --- | --- | --- | --- |
| root | `scripts/*.test.mjs` | the commit guards themselves | CI, on Linux and Windows |
| website | `website/scripts/*.test.mjs` | the page generator | pre-commit drift check, CI |
| frontend | `frontend/src/**` | components and stores, with MSW | pre-push, CI |

The authorisation policy has its own suite, in Rego beside the rules it tests
(`policy/sdlc/**/*_test.rego`). `node scripts/opa.mjs test` runs it with OPA from an image pinned by
version and digest, on `pre-push` and in CI's Guards job, and `pre-commit` checks that the Rego is
formatted and the committed bundle is what it compiles to ([Governance](/guide/governance#changing-the-policy)).

The root suite exists because the guards are the one part of this repository whose failure is
silent: a guard that has stopped refusing looks exactly like a guard with nothing to refuse, since
commits keep succeeding either way. Each test drives the real script against a throwaway repository
under the OS temp directory - never the working repository, and never `origin`. It runs on both
platforms because path separators and line endings are where these scripts break.

```bash
npm run test:unit         # at the repository root
```

Unit tests must not start a Spring context. If a test needs one, it belongs in `integrationTest`.

Commands:

```bash
cd backend
./gradlew test              # unit only, fast
./gradlew integrationTest   # Spring plus real Neo4j
./gradlew acceptanceTest    # Gherkin features
./gradlew contractTest      # Pact provider verification
./gradlew check             # everything above, plus ktlint and detekt
./gradlew evalTest          # answer quality against the golden questions; not part of check
```

Frontend:

```bash
cd frontend
npm run test:unit -- --run  # Vitest, with MSW for HTTP; without --run it stays in watch mode
npm run test:contract       # Pact consumer tests, regenerating contracts/pacts/
npm run verify              # lint, typecheck, unit tests, contract tests, build

cd e2e
npm ci                                          # once
npx playwright install --with-deps chromium     # once
npx playwright test         # starts the compose stack itself, then runs the browser tests on :5173
```

In CI a failed browser test is retried twice, so that the retry records a trace, but a test that
fails and then passes on a retry still fails the run (`failOnFlakyTests`). A retry that turns red
into green hides races like the one in #148, and a real regression would be hidden the same way. A
browser test waits for what it reads with Playwright's web-first assertions (`expect(locator)...`),
never by reading a locator once straight after the click that loads it.

The browser suite runs against the default stack, which is behind the Keycloak login (#118). Its
`setup` project (`e2e/tests/auth.setup.ts`) signs `dan` in through the real login page and keeps the
session; every test then starts from that session, renewed with its refresh token, through the
fixture in `e2e/tests/fixtures.ts`, and its `request` carries his token. A test that must start
signed out says `test.use({ signedIn: false })`: the smoke test does, signing in through Keycloak,
creating a node and reading `dan` as its writer. The scope and service-principal specs sign their
own users in, with Playwright's plain `test`.

The graph view ([#9](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/9)) draws on a canvas, which has no DOM for a locator to read. In
test mode, and in the browser whenever the page is opened with `?e2e=1`, the view hands its
Cytoscape instance to the page as `window.__cy` and sets `window.__cyReady` once a layout has
stopped, so `e2e/tests/graph-view.spec.ts` waits for that and then asks Cytoscape what it drew.
That spec seeds its own nodes under unique names through the API, and marks an edge inferred through
`e2e/support/neo4j.ts`, which talks to Neo4j's HTTP endpoint (`NEO4J_HTTP_URL`, `NEO4J_USERNAME`,
`NEO4J_PASSWORD`), since no API writes an inferred fact. In the unit tests jsdom has no canvas
either, so `frontend/src/test/fakeCytoscape.ts` stands in for Cytoscape: it records the elements,
layouts and classes the view asks for, and lets a test tap a node.

`e2e/conformance` is a separate Playwright suite with its own config: the deployment contract in
[Deployment](/guide/deployment), run against any base URL with no browser. CI runs it against the
compose stack, once writable and behind the login where D5 must fail, and once in the anonymous
read-only mode, the dogfood instance's, where everything must pass; the dogfood deploy runs it
against the live instance.

`npm run verify` does not run `format:check`, but CI does, so run `npm run format:check` (or
`npm run format`) before pushing a frontend change; the pre-commit hook formats staged files, which
covers the usual case.

## Lint

```bash
cd backend
./gradlew ktlintCheck     # reports in build/reports/ktlint/, plain and checkstyle
./gradlew ktlintFormat    # fixes what it can
./gradlew detekt          # reports in build/reports/detekt/, html and sarif
./gradlew ontologyLint    # every ontology type and property describes itself (docs/ONTOLOGY.md, #81)
./gradlew ontologyLint --report-data   # also lists stored values outside their enums (needs NEO4J_URI)
./gradlew -p buildSrc test             # the code generator's and the ontology lint's own tests

cd frontend
npm run lint              # eslint .
npm run lint:fix          # eslint . --fix
npm run format:check      # prettier --check .

cd e2e
npm run lint              # reuses the frontend flat config

npm run actionlint -- .github/workflows/*.yml   # GitHub workflow files, at the repository root
```

## Gates

| Hook | What runs |
| --- | --- |
| `commit-msg` | commitlint: conventional format, known scope, issue reference required (except for commits signed by Dependabot, which have no issue to reference) |
| `pre-commit` | ktlint format and restage, detekt, ESLint and Prettier on staged files, actionlint on workflows, `ontologyDriftCheck` and `ontologyLint` when the registry is staged, `logEventDriftCheck` when the event registry is staged, the SLO rule drift check and promtool when anything under `ops/` is staged, the dashboard check when `ops/grafana/` or `docs/OBSERVABILITY.md` is staged, the website drift check when a documentation source is staged, `opa fmt` and the policy bundle check when the policy, its bundle or the registry is staged, and the guards below |
| `pre-merge-commit` | the file guards, over what the merge is about to commit. Git runs this instead of `pre-commit` for a merge that commits automatically |
| `pre-push` | the branch guard, `./gradlew check`, the Rego tests, the SLO rule drift check and promtool, the frontend verify chain, and a check that `contracts/pacts/` matches what the consumer tests just regenerated |

### Guards

Five `pre-commit` jobs are not linters: they refuse a commit rather than report on it, because what
they catch cannot be fixed by a later commit ([ADR-0007](/adr/0007-commit-guards)).

| Guard | Refuses | Way out |
| --- | --- | --- |
| `protected-branch` | committing while `main` or `master` is checked out, and any push that would write one | `ALLOW_MAIN=1`, or `PROTECTED_BRANCHES` to change the list |
| `hygiene` | conflict markers, files over 512 KiB, credential files (`.env`, keys, keystores) | `HYGIENE_MAX_BYTES`, `.hygieneignore` |
| `secrets` | secretlint's recommended ruleset: tokens, cloud keys, private keys, basic auth in URLs | `.secretlintignore` |
| `config-secrets` | a credential in deployment configuration (`backend/src/main/resources`, `fly/`, `ops/`, `.github/`) where a reference belongs (a `${...}` placeholder, a GitHub Actions secret, or a `$VAR` shell variable): a literal under a key such as `password` or `client-secret`, a private key block, a known token prefix, or a long encoded run ([#48](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/48), D8) | a `not-a-secret` comment on the line |
| `lefthook-config` | a `lefthook.yml` that no longer parses | — |

A leaked credential has to be rotated, a large file cannot be removed without rewriting history, and
a direct push to `main` skips review and trips the push-triggered CI run on the default branch.

They run on merges too. Git does not run `pre-commit` for a merge commit - it runs
`pre-merge-commit` - so without that hook a merge would introduce content no guard had ever seen. A
conflicted merge arrives by the other road: git stops without creating a commit, and the separate
`git commit` recording the resolution runs `pre-commit`. Each
way out is a named, visible decision, unlike `LEFTHOOK=0`, which turns off every gate at once.

Run them over the whole repository without committing:

```bash
npm run guards            # hygiene and config-secrets over every tracked file, secretlint over the working tree, lefthook validate
node scripts/guards.mjs hygiene   # or secrets, config-secrets, or config, on its own
npm run test:unit         # the guards' own tests
```

That is also a CI job, because a guard that lived only in a hook would be the one check `LEFTHOOK=0`
disables permanently.

### Why tests do not run on commit

Note what `pre-commit` does not do: run tests. That is deliberate. This workflow requires committing
a failing acceptance test before the code that satisfies it, so a hook that ran tests on commit
would make the required process impossible without bypassing it, and a bypass that becomes routine
is not a gate.

Tests run on push instead, against the state actually being shared. Intermediate red commits inside
a branch are expected and fine, as long as the tip of the branch is green.

CI re-runs all of it and adds what no hook runs: the browser end-to-end job, the website job
(generator tests, drift, build, site tests), `format:check` and hadolint on both Dockerfiles
(configured in `.hadolint.yaml`), because a hook can be skipped and a CI check cannot. The
end-to-end job also writes the two image sizes to its summary, and starts the backend image without
`NEO4J_URI` to check that it refuses to. The one hook with no CI counterpart is `protected-branch`; CI cannot stop a direct
push to `main`, it can only turn red afterwards.

Hooks are installed by `npm install` at the repository root, which runs `lefthook install`. If hooks
are not firing, run it again and confirm `.git/hooks/pre-commit` exists.

`LEFTHOOK=0 git commit` bypasses the hooks. It exists for emergencies such as committing a fix while
the toolchain itself is broken. Using it to avoid a failing test defeats the point of having gates,
and CI will fail anyway.

## Answer quality

Whether the graph's answers are *right* is scored separately from whether the code does what it was
written to do ([#32](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/32),
[ADR-0027](/adr/0027-answer-quality-is-scored-against-golden-questions)). `./gradlew evalTest`
seeds a Testcontainers Neo4j from the fixtures under `eval/fixtures/`, asks every golden question in
`eval/questions/` through the agent query API (or `/graphql` for a question asked as a person), and
scores each answer:

| Metric | Over | Means |
| --- | --- | --- |
| `precision` | node ids | share of returned nodes that were expected |
| `recall` | node ids | share of expected nodes returned |
| `f1` | node ids | their harmonic mean |
| `weightedRecall` | node ids | recall, each node counted at the confidence the answer gave it |
| `edgePrecision`, `edgeRecall`, `edgeF1` | `(type, from, to)` | the same over relationships, where a question names them |

The run fails when a question returns a node it lists as `forbidden`, when a question or a query type
falls below its floors in `eval/thresholds.yaml`, when a type's p95 latency passes the ceiling
(`latencyP95Ms`, 1500 ms), or when a type's score falls more than 0.02 below `eval/baseline.json`.
It writes `backend/build/reports/eval/report.json` and `report.md`; CI puts the Markdown in the job
summary and on the pull request.

A question is one file, named by its id:

```yaml
id: q-who-owns-payments
query: whoOwns                       # a persisted query
variables: { nodeId: "Repository:github.com/acme/payments" }
fixtures: [core]                     # eval/fixtures/core.yaml
expected:
  nodes: ["Team:payments-team"]      # node ids, Type:key
  edges:                             # optional; as stored, whichever way the query walked them
    - { type: OWNED_BY, from: "Repository:github.com/acme/payments", to: "Team:payments-team" }
  forbidden: ["Team:web-team"]       # returning one fails the question
thresholds: { recall: 1.0 }          # optional; overrides the type's floors
subject: { kind: agent }             # or { kind: user, roles: [viewer] }
tags: [who-owns, github]
```

```bash
cd backend
./gradlew evalTest                                  # score, fail on a floor or a regression
./gradlew evalTest -Deval.regression-tolerance=0.05 # allow more drift from the baseline
./gradlew updateEvalBaseline                        # rewrite eval/baseline.json from a passing run
```

`updateEvalBaseline` writes the baseline only when the run passed, and the new file is committed like
any other change, so lowering it is something a reviewer sees. The unit suite's `GoldenSetTest`
checks the set itself without a database: every question names a persisted query and fixtures that
exist, and every node and relationship it expects is in one of them. When a defect in an answer is
fixed, add the question that would have caught it.

## Testcontainers

`integrationTest` and `acceptanceTest` start a real Neo4j in Docker rather than mocking the database,
because most of the interesting bugs in a graph application live in the Cypher.

Docker must be running. To keep the container alive between runs instead of paying startup on every
invocation, add this to `~/.testcontainers.properties`:

```properties
testcontainers.reuse.enable=true
```

Reuse is a local convenience. CI creates a fresh container each run.

Every acceptance scenario starts from an empty graph: a Cucumber `@Before` hook runs
`MATCH (n) DETACH DELETE n`. Scenarios must not depend on each other's data.

There is no separate slow suite. A test that measures, like `ImpactPerformanceIT` (a depth-5 blast
radius over 10,003 nodes, [#21](https://github.com/MaximumTrainer/SdlcKnowledgeGraph/issues/21)),
runs in `integrationTest`, prints what it measured and asserts a ceiling several times the target, so
a busy CI runner does not fail it while a query gone quadratic still does. It removes what it seeded,
because the integration tests share one database.

## Contract tests

The frontend and backend are tested against each other without running both at once. Consumer tests
in `frontend/src/services/__pact__/` produce pact files into `contracts/pacts/`, which are committed.
The backend's `contractTest` suite verifies itself against those files using `@PactFolder`, so no
Pact broker is needed (see [ADR-0004](/adr/0004-pact-folder-no-broker)).

If the frontend changes what it expects, the pact file changes, and the backend suite fails until it
complies. That is the point.

### The consumer side

`npm run test:contract` runs only `src/**/*.pact.spec.ts`, in the node environment and one file at a
time, because Pact starts an HTTP mock server per file. It deletes `contracts/pacts/` first: Pact
merges into an existing document, so without that an interaction you renamed would linger and the
committed contract would stop being a faithful render of the specs.

A consumer test drives the real functions in `src/services/api.ts` — pointing `apiClient` at the mock
server — rather than a copy of the request they make. A pact written against a hand-rolled `fetch`
documents the test, not the application.

### The provider side

`./gradlew contractTest` boots the application on a random port against a Testcontainers Neo4j and
replays every interaction. Each one names a **provider state**: the graph the backend must be in for
the interaction to make sense. The handlers live in
`backend/src/contractTest/.../ProviderStates.kt`, every one of them starting from an empty graph, and
`ProviderStatesTest` asserts that the set of handlers and the set of states named by the committed
pacts are the same. Adding an interaction with a new state therefore fails fast and locally, rather
than as a verification error later.

An empty `contracts/pacts/` fails the suite with `NoPactsFoundException`. Deleting the contract tests
turns the build red, not green.

### Keeping the two in step

`pre-push` and CI run `git diff --exit-code -- contracts/pacts` after the consumer tests, so a change
to what the frontend expects cannot be pushed without the regenerated pact that the provider will be
verified against.

## Website tests

The website is generated from the sources in this repository, so its tests assert the built site
against those sources rather than against fixed text: the ontology reference is checked against every
node type in `ontology.json`, and the ADR index against every file in `docs/adr`. A node type or a
record added later is therefore covered on the day it is added.

```bash
cd website
npm run test:unit     # the generators, including link rewriting
npm run drift         # fails if a page is stale, or if a page nothing generates exists
npm run test:site     # Playwright against a real build served by vitepress preview
npm run verify        # all of the above, plus the build
```

`npm run drift` is what `pre-commit` runs when a source changes. The build itself is a test too:
`ignoreDeadLinks` is off, so a link to a page that does not exist fails it.

## Writing a good acceptance test

Drive the application from outside, through HTTP or the browser. Do not reach into Spring beans to
set up state that a user would have to create through the API.

Assert on what the user asked for. `Then the response status is 404 and the body names the missing
node` is a requirement. `Then upsertEdge throws NodeNotFoundException` is an implementation detail
that will make the test fail the next time someone refactors correctly.

Keep step definitions thin. They translate Gherkin into HTTP calls and assertions, nothing more.

## Asserting on meters

In a unit test, give the class a `SimpleMeterRegistry` and read the meter back by name and tags, in
Micrometer's dotted form (`SyncMetricsTest`, `InstrumentedGraphStoreTest`):

```kotlin
val meters = SimpleMeterRegistry()
val metrics = SyncMetrics(meters, clock)
// ... drive the code ...
val runs = meters.find("sdlc.sync.runs").tags("connector", "fake", "status", "SUCCESS").counter()
assertThat(runs?.count()).isEqualTo(1.0)
```

A gauge is read with `.gauge()?.value()`, and a timer's buckets with
`timer.takeSnapshot().histogramCounts()`. Pass a clock the test controls wherever time is measured,
so a duration or an age is an exact number rather than a range.

An acceptance test reads `/actuator/prometheus`, as a scraper would, so it sees the Prometheus names
(`sdlc_sync_runs_total`). The suite shares one application across scenarios, so a counter's absolute
value depends on which scenarios ran first: tag the feature `@metrics`, which scrapes once before the
scenario, and assert how far a series moved (`MetricsSteps`):

```gherkin
Then the series 'sdlc_sync_runs_total{connector="fake",status="SUCCESS"}' went up by 1
And the series 'sdlc_sync_freshness_seconds{connector="fake"}' is less than 60
```

Only the labels named are matched, and every series carrying them is summed. A gauge says what is
true now, so `is` and `is less than` read it as it stands. A Spring Boot test outside the acceptance
suite that scrapes the endpoint needs `@AutoConfigureObservability`, or the test context has no
Prometheus registry (`PrometheusScrapeIT`).

## Alert rules

The alert rules in `ops/alerts` are tested with promtool (#44). `ops/alerts/tests/*.test.yml` feed
series into the rules and say which alerts fire and which do not; every alert has a case of each.
`node scripts/promtool.mjs` checks every rule file and runs every test file, from the pinned
`prom/prometheus` image, so the only prerequisite is Docker. `node scripts/slo-rules.mjs --check`
fails while `ops/alerts/generated/slo.rules.yml` differs from what `ops/slo.yaml` renders. Both run in
CI (the Guards job), on `pre-push`, and on `pre-commit` when `ops/` changes. `AlertRunbookTest`, in
the backend unit suite, holds every alert to a runbook and every runbook to an alert.

The same script checks the Alertmanager config with `amtool`, from the pinned `prom/alertmanager`
image, and resolves every case in `ops/alertmanager/tests/routes.test.yml` to the receiver the case
names. `scripts/alertmanager-config.test.mjs`, in the root script tests, checks the inhibit rule and
that no webhook URL is committed.

## Dashboards

`node scripts/dashboard.mjs` checks the Grafana dashboard under `ops/grafana/dashboards` (#29). Every
metric a panel's PromQL reads must be listed in the Metrics table of `docs/OBSERVABILITY.md`, every
panel must query the provisioned Prometheus datasource, and every query is wrapped as a recording
rule and loaded with `promtool check rules` from the pinned `prom/prometheus` image, so a query that
does not parse fails. `--static` skips promtool when Docker is not running. It runs in CI (the
Guards job) and on `pre-commit` when the dashboard, its script or `docs/OBSERVABILITY.md` is staged.
`scripts/dashboard.test.mjs`, in the root script tests, covers how metric names are read out of a
query, and checks the committed dashboard, its datasource and the Grafana service in `compose.yaml`.
The CI end-to-end job proves the rest against running containers: Grafana has provisioned the
dashboard, its datasource is healthy, and the API's metrics reach it.
