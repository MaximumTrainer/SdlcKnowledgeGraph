plugins {
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.spring") version "2.0.21"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
    `jvm-test-suite`
}

group = "com.repodatagraph"
version = "0.0.1-SNAPSHOT"

// META-INF/build-info.properties, so /actuator/info can report the version it was built as (#48, D2).
// Without the time, so an unchanged build stays up to date instead of rebuilding for a timestamp.
springBoot {
    // Named, since the ontology migration dry run (#33) is a second `main` on the classpath.
    mainClass.set("com.repodatagraph.RepoDataGraphApplicationKt")
    buildInfo {
        excludes.set(setOf("time"))
    }
}

val cucumberVersion = "7.20.1"

// The Model Context Protocol's Java SDK (#31, #97, ADR-0021): the server the API serves at /mcp, and
// the client the acceptance suite drives it with. Pinned, like every dependency; one version for both.
val mcpVersion = "1.1.5"

// JTokkit (#79): cl100k_base, to calibrate the token heuristic and for a deployment that wants exact counts.
val jtokkitVersion = "1.1.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict")
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // /actuator/prometheus (#44, FR7). Only the endpoint needs it; the application meters through Micrometer.
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    // One JSON object per log line under the docker profile (#44), so a platform can aggregate the logs.
    implementation("net.logstash.logback:logstash-logback-encoder:8.1")
    implementation("org.springframework.boot:spring-boot-starter-data-neo4j")
    implementation("org.springframework.boot:spring-boot-starter-graphql")
    // The API as an OAuth 2 resource server: bearer JWTs from a configured issuer (#114, ADR-0005).
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.17")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    // The ontology registry is YAML on the classpath, read at startup.
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // The authorisation policy (#30, #95, ADR-0020): the Rego under policy/ compiled to WebAssembly
    // and evaluated in-process on a pure-Java runtime, so no OPA server has to run beside the API.
    implementation("com.styra.opa:opa-java-wasm:1.1.0")
    // The MCP server at /mcp (#31, #97, ADR-0021): stateless streamable HTTP on the servlet container.
    implementation("io.modelcontextprotocol.sdk:mcp-core:$mcpVersion")
    implementation("io.modelcontextprotocol.sdk:mcp-json-jackson2:$mcpVersion")
    // Exact cl100k_base token counts for context packs (#79, docs/adr/0022): compiled against, never
    // shipped. The heuristic estimator is the default and is calibrated against it in the unit
    // tests; a deployment that wants exact counts adds the jar and sets contextpack.tokenizer=cl100k.
    compileOnly("com.knuddels:jtokkit:$jtokkitVersion")

    // Unit-test suite only. Pact lives in the contractTest suite; Testcontainers and Cucumber in
    // the integrationTest and acceptanceTest suites (see the `testing { }` block below).
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.4.0")
    testImplementation("org.springframework.graphql:spring-graphql-test")
    testImplementation("com.knuddels:jtokkit:$jtokkitVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

ktlint {
    version.set("1.3.1")
    android.set(false)
    // Generated from the event registry and drift-checked byte for byte (#44): formatting it would
    // make it differ from what the generator writes.
    filter { exclude("**/observability/LogEvents.kt") }
    reporters {
        // PLAIN for a readable console failure, CHECKSTYLE for CI to render as annotations.
        reporter(org.jlleitschuh.gradle.ktlint.reporter.ReporterType.PLAIN)
        reporter(org.jlleitschuh.gradle.ktlint.reporter.ReporterType.CHECKSTYLE)
    }
}

// detekt 1.23.7 embeds Kotlin 2.0.10 and refuses to run against a different compiler version.
// Pin the Kotlin artifacts on detekt's own classpath; this does not affect how the project compiles.
// See https://detekt.dev/docs/gettingstarted/gradle#dependencies
configurations.matching { it.name == "detekt" }.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion("2.0.10")
        }
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("config/detekt/detekt.yml"))
    baseline = file("config/detekt/baseline.xml")
    source.setFrom(files("src"))
}

// The generated event functions are one-liners by construction, and checked against the registry
// rather than against style rules.
tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach { exclude("**/observability/LogEvents.kt") }

// detekt runs its own embedded Kotlin compiler and refuses to start when the Kotlin on *its*
// classpath is not the one it was built against:
//
//     detekt was compiled with Kotlin 2.0.21 but is currently running with 2.0.10
//
// Spring's dependency-management plugin manages every org.jetbrains.kotlin artifact to the version it
// sees for the project, and that reaches detekt's classpath too, where it has no business. Pinning
// detekt's own Kotlin keeps the two independent, so a Kotlin upgrade is no longer silently a detekt
// upgrade as well, and the other way round (#138).
//
// The value is detekt's, not the project's. It changes when detekt does.
val detektKotlinVersion = "2.0.21"

configurations.matching { it.name.startsWith("detekt") }.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") useVersion(detektKotlinVersion)
    }
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    reports {
        html.required.set(true)
        // SARIF so CI can surface findings inline on the pull request.
        sarif.required.set(true)
        xml.required.set(false)
        txt.required.set(false)
    }
}

/**
 * The ontology registry is the single declaration of the model; these tasks render it into the
 * forms other layers would otherwise hand-write. Generated files are committed so an ontology change
 * shows its full effect in the diff, and `ontologyDriftCheck` makes it impossible to commit the
 * registry change without them.
 */
val ontologyDir = layout.projectDirectory.dir("src/main/resources/ontology/v1")
val generatedSdl = layout.projectDirectory.file("src/main/resources/graphql/schema.generated.graphqls")
val generatedTs = layout.projectDirectory.file("../frontend/src/generated/ontology.ts")
val generatedJson = layout.projectDirectory.file("src/main/resources/ontology/v1/ontology.json")

// The sensitivity labels the authorisation policy reads (#30), as data in its bundle under policy/.
val generatedPolicyData = layout.projectDirectory.file("../policy/sdlc/ontology/data.json")

// The MCP tools an agent sees (#97, ADR-0021): one per read, one upsert per writable type.
val generatedMcpTools = layout.projectDirectory.file("src/main/resources/mcp/tools.json")

val generateOntology by tasks.registering(OntologyCodegenTask::class) {
    group = "ontology"
    description = "Generates GraphQL SDL, TypeScript types and the ontology JSON fixture from the registry"
    ontologyDirectory.set(ontologyDir)
    graphqlOutput.set(generatedSdl)
    typescriptOutput.set(generatedTs)
    jsonOutput.set(generatedJson)
    policyDataOutput.set(generatedPolicyData)
    mcpToolsOutput.set(generatedMcpTools)
}

val ontologyDriftCheck by tasks.registering(OntologyDriftCheckTask::class) {
    group = "verification"
    description = "Fails when the committed generated ontology files no longer match the registry"
    ontologyDirectory.set(ontologyDir)
    graphqlOutput.set(generatedSdl)
    typescriptOutput.set(generatedTs)
    jsonOutput.set(generatedJson)
    policyDataOutput.set(generatedPolicyData)
    mcpToolsOutput.set(generatedMcpTools)
}

tasks.named("check") { dependsOn(ontologyDriftCheck) }

/**
 * Fails the build when the registry does not describe itself (#81): a property without a description
 * or example, an example the API would refuse, an unknown format, a deprecation replaced by nothing.
 * Every finding names its registry path and a rule code that docs/ONTOLOGY.md explains.
 * `--warn-only` relaxes ONT009, the one rule about taste.
 */
val ontologyLint by tasks.registering(OntologyLintTask::class) {
    ontologyDirectory.set(ontologyDir)
    // ontology.json is generated into the same directory; the lint reads only the YAML beside it.
    mustRunAfter(generateOntology)
}

tasks.named("check") { dependsOn(ontologyLint) }

/**
 * The persisted queries an agent may run (#31 FR2, ADR-0021): each document under graphql/persisted
 * addressed by the SHA-256 of its text, in a manifest committed beside them and checked like the
 * ontology's generated files, so the ids an agent was given never silently change.
 */
val persistedQueryDir = layout.projectDirectory.dir("src/main/resources/graphql/persisted")
val persistedQueryManifest = layout.projectDirectory.file("src/main/resources/graphql/persisted-queries.json")

val generatePersistedQueryManifest by tasks.registering(PersistedQueryManifestTask::class) {
    group = "graphql"
    description = "Writes the persisted query manifest from the documents under graphql/persisted"
    queryDirectory.set(persistedQueryDir)
    manifest.set(persistedQueryManifest)
}

val persistedQueryManifestCheck by tasks.registering(PersistedQueryManifestCheckTask::class) {
    group = "verification"
    description = "Fails when the committed persisted query manifest is not what the documents make"
    queryDirectory.set(persistedQueryDir)
    manifest.set(persistedQueryManifest)
}

tasks.named("check") { dependsOn(persistedQueryManifestCheck) }

/**
 * The log event registry (#44) is the single declaration of what the application may log; these
 * render it into the only way to log (`LogEvents.kt`) and the JSON the website shows. Committed and
 * drift-checked like the ontology's outputs.
 */
val eventRegistry = layout.projectDirectory.file("src/main/resources/observability/events.yaml")
val generatedLogEvents = layout.projectDirectory.file("src/main/kotlin/com/repodatagraph/observability/LogEvents.kt")
val generatedEventsJson = layout.projectDirectory.file("src/main/resources/observability/events.json")

val generateLogEvents by tasks.registering(LogEventCodegenTask::class) {
    group = "observability"
    description = "Generates LogEvents.kt and events.json from the log event registry"
    registryFile.set(eventRegistry)
    kotlinOutput.set(generatedLogEvents)
    jsonOutput.set(generatedEventsJson)
}

val logEventDriftCheck by tasks.registering(LogEventDriftCheckTask::class) {
    group = "verification"
    description = "Fails when the committed LogEvents.kt or events.json no longer match the registry"
    registryFile.set(eventRegistry)
    kotlinOutput.set(generatedLogEvents)
    jsonOutput.set(generatedEventsJson)
}

/**
 * `./gradlew ontologyMigrateDryRun [-Pfrom=1.3.0] [-Pmigrations=classpath:ontology/migrations/]`
 * (#33): prints the Cypher each shipped ontology migration would run, and with `from` which a graph
 * on that version would run or record as a baseline. Connects to nothing and changes nothing.
 */
val ontologyMigrateDryRun by tasks.registering(JavaExec::class) {
    group = "ontology"
    description = "Prints what each ontology migration would run, without connecting to a graph"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.repodatagraph.tools.OntologyMigrateDryRunKt")
    val from = providers.gradleProperty("from")
    val migrations = providers.gradleProperty("migrations")
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOfNotNull(from.orNull?.let { "--from=$it" }, migrations.orNull?.let { "--location=$it" })
        },
    )
}

tasks.named("check") { dependsOn(logEventDriftCheck) }

// `src/testSupport/kotlin` holds helpers shared by more than one suite (currently the Testcontainers
// Neo4j configuration used by both integrationTest and acceptanceTest). The Kotlin plugin compiles
// `.kt` files found in a source set's java source directories, so adding the directory is enough.
val sharedTestSupport = "src/testSupport/kotlin"

// The answer-quality harness (#32, ADR-0027): the loaders, the scorer, the thresholds, the baseline and
// the runner. Compiled into the unit suite, which tests it without Spring or Docker, into the acceptance
// suite, which runs it in-process against a tiny fixture set, and into evalTest, which runs the golden
// set. Never into the application.
val evalHarness = "src/evalHarness/kotlin"

// The golden set itself: fixtures, questions, thresholds and the accepted baseline.
val evalDirectory = rootDir.resolve("../eval")

/**
 * Four suites, so that git hooks can run a fast gate on commit and the full gate on push
 * (see lefthook.yml and docs/TESTING.md):
 *   test           unit tests only, no Spring context and no Docker
 *   integrationTest Spring slices and adapters against a real Neo4j (Testcontainers)
 *   acceptanceTest  Gherkin features driving the running application, outside-in
 *   contractTest    Pact provider verification against the pacts in contracts/pacts
 */
testing {
    suites {
        val test by getting(JvmTestSuite::class) {
            useJUnitJupiter()
            sources { java.srcDir(evalHarness) }
            targets.all {
                testTask.configure {
                    // `./gradlew test -DupdateGolden=true` rewrites eval/golden/context-packs (#79),
                    // which a change to a renderer must commit with it.
                    systemProperty("updateGolden", providers.systemProperty("updateGolden").getOrElse("false"))
                    // eval/golden holds the context packs; the rest of eval/ is the golden set GoldenSetTest checks (#32).
                    inputs.files(fileTree(rootDir.resolve("../eval"))).withPropertyName("goldenSet")
                }
            }
        }

        val integrationTest by registering(JvmTestSuite::class) {
            useJUnitJupiter()
            sources { java.srcDir(sharedTestSupport) }
            dependencies {
                // `project()` contributes the project's classes but not its implementation
                // dependencies, so the suites restate the parts of the runtime they compile against.
                implementation(project())
                implementation("org.springframework.boot:spring-boot-starter-web")
                implementation("org.springframework.boot:spring-boot-starter-data-neo4j")
                // TestPrincipalConfig in src/testSupport replaces the API's JWT decoder (#118).
                implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
                implementation("org.springframework.boot:spring-boot-starter-test")
                implementation("org.springframework.boot:spring-boot-testcontainers")
                implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
                implementation("org.testcontainers:junit-jupiter")
                implementation("org.testcontainers:neo4j")
                // A fake GitHub, so the connector is driven against real HTTP - pagination, rate
                // limit headers and all - rather than against a mocked client that cannot get those
                // wrong. Standalone: it brings its own shaded Jetty and does not fight Boot's. On
                // every suite that compiles src/testSupport, because FakeGitHub lives there.
                implementation("org.wiremock:wiremock-standalone:3.13.2")
            }
            targets.all {
                testTask.configure {
                    shouldRunAfter(test)
                    // Gradle's -D lands on the daemon, not on the forked test JVM, so
                    // `./gradlew integrationTest -DupdateOpenApi=true` needs this passthrough to
                    // reach OpenApiExportTest.
                    systemProperty("updateOpenApi", providers.systemProperty("updateOpenApi").getOrElse("false"))
                }
            }
        }

        val acceptanceTest by registering(JvmTestSuite::class) {
            useJUnitJupiter()
            sources {
                java.srcDir(sharedTestSupport)
                java.srcDir(evalHarness)
            }
            dependencies {
                implementation(project())
                implementation("org.springframework.boot:spring-boot-starter-web")
                implementation("org.springframework.boot:spring-boot-starter-data-neo4j")
                // TestPrincipalConfig in src/testSupport replaces the API's JWT decoder (#118).
                implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
                implementation("org.springframework.boot:spring-boot-starter-test")
                implementation("org.springframework.boot:spring-boot-testcontainers")
                implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
                implementation("org.testcontainers:junit-jupiter")
                implementation("org.testcontainers:neo4j")
                // A fake GitHub, so the connector is driven against real HTTP - pagination, rate
                // limit headers and all - rather than against a mocked client that cannot get those
                // wrong. Standalone: it brings its own shaded Jetty and does not fight Boot's. On
                // every suite that compiles src/testSupport, because FakeGitHub lives there.
                implementation("org.wiremock:wiremock-standalone:3.13.2")
                // A real MCP client (#31, #97), so the scenarios drive /mcp as an agent's host would.
                implementation("io.modelcontextprotocol.sdk:mcp-core:$mcpVersion")
                implementation("io.modelcontextprotocol.sdk:mcp-json-jackson2:$mcpVersion")
                implementation("io.cucumber:cucumber-java:$cucumberVersion")
                implementation("io.cucumber:cucumber-spring:$cucumberVersion")
                implementation("io.cucumber:cucumber-junit-platform-engine:$cucumberVersion")
                implementation("org.junit.platform:junit-platform-suite")
                // The eval harness reads its fixtures and questions as YAML (#32).
                implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
            }
            targets.all { testTask.configure { shouldRunAfter(test, integrationTest) } }
        }

        /**
         * The golden question set (#32, ADR-0027): boots the application on Testcontainers Neo4j, seeds
         * eval/fixtures through the graph store, asks every eval/questions entry through the agent query
         * API, and fails below eval/thresholds.yaml or on a regression from eval/baseline.json. Not part of
         * `check`: CI's eval job runs it on its own. Reports land in build/reports/eval.
         *
         *   ./gradlew evalTest                                   run and score the golden set
         *   ./gradlew evalTest -Deval.regression-tolerance=0.05  allow more drift from the baseline
         *   ./gradlew evalTest -Deval.publish=true               also keep the report as the latest EvalRun
         */
        val evalTest by registering(JvmTestSuite::class) {
            useJUnitJupiter()
            sources {
                java.srcDir(sharedTestSupport)
                java.srcDir(evalHarness)
            }
            dependencies {
                implementation(project())
                implementation("org.springframework.boot:spring-boot-starter-web")
                implementation("org.springframework.boot:spring-boot-starter-data-neo4j")
                implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
                implementation("org.springframework.boot:spring-boot-starter-test")
                implementation("org.springframework.boot:spring-boot-testcontainers")
                implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
                implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
                implementation("org.testcontainers:junit-jupiter")
                implementation("org.testcontainers:neo4j")
                // src/testSupport compiles against the fake GitHub, so every suite that shares it has it.
                implementation("org.wiremock:wiremock-standalone:3.13.2")
            }
            targets.all {
                testTask.configure {
                    shouldRunAfter(test)
                    systemProperty("eval.dir", evalDirectory.absolutePath)
                    systemProperty(
                        "eval.reports",
                        layout.buildDirectory
                            .dir("reports/eval")
                            .get()
                            .asFile.absolutePath,
                    )
                    listOf("eval.regression-tolerance", "eval.publish", "eval.updateBaseline", "eval.gitSha").forEach { name ->
                        providers.systemProperty(name).orNull?.let { systemProperty(name, it) }
                    }
                    providers.environmentVariable("GITHUB_SHA").orNull?.let { systemProperty("eval.gitSha", it) }
                    inputs.dir(evalDirectory).withPropertyName("goldenSet")
                    // What it scores is the running application, so it never counts as up to date.
                    outputs.upToDateWhen { false }
                    // The failures are in the assertion; the scores are in build/reports/eval/report.md.
                    testLogging {
                        events("failed")
                        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                    }
                }
            }
        }

        val contractTest by registering(JvmTestSuite::class) {
            useJUnitJupiter()
            sources { java.srcDir(sharedTestSupport) }
            dependencies {
                implementation(project())
                implementation("org.springframework.boot:spring-boot-starter-web")
                implementation("org.springframework.boot:spring-boot-starter-data-neo4j")
                // TestPrincipalConfig in src/testSupport replaces the API's JWT decoder (#118).
                implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
                implementation("org.springframework.boot:spring-boot-starter-test")
                implementation("org.springframework.boot:spring-boot-testcontainers")
                implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
                implementation("org.testcontainers:junit-jupiter")
                implementation("org.testcontainers:neo4j")
                // A fake GitHub, so the connector is driven against real HTTP - pagination, rate
                // limit headers and all - rather than against a mocked client that cannot get those
                // wrong. Standalone: it brings its own shaded Jetty and does not fight Boot's. On
                // every suite that compiles src/testSupport, because FakeGitHub lives there.
                implementation("org.wiremock:wiremock-standalone:3.13.2")
                implementation("au.com.dius.pact.provider:junit5spring:4.6.21")
            }
            targets.all {
                testTask.configure {
                    shouldRunAfter(test)
                    // No broker (ADR-0004), so nothing is published back; verification is local only.
                    systemProperty("pact.verifier.publishResults", "false")
                }
            }
        }
    }
}

/**
 * `./gradlew ontologyLint --report-data`: after the lint, list the values already stored against a
 * running graph that fall outside their enums (#81), for a migration (#33) to be written from. The
 * graph is named by NEO4J_URI, NEO4J_USERNAME and NEO4J_PASSWORD. Informational: it prints and never
 * fails the build. Wired only when the flag is given, so a plain lint compiles no test code.
 */
val enumConformanceReport by tasks.registering(Test::class) {
    group = "verification"
    description = "Lists stored values outside their enums in the graph NEO4J_URI names (ontologyLint --report-data)"
    val suite = testing.suites.named<JvmTestSuite>("integrationTest").get()
    testClassesDirs = suite.sources.output.classesDirs
    classpath = suite.sources.runtimeClasspath
    useJUnitPlatform()
    filter { includeTestsMatching("*EnumConformanceDataReport") }
    systemProperty("ontology.reportData.uri", providers.environmentVariable("NEO4J_URI").getOrElse(""))
    systemProperty("ontology.reportData.username", providers.environmentVariable("NEO4J_USERNAME").getOrElse("neo4j"))
    systemProperty("ontology.reportData.password", providers.environmentVariable("NEO4J_PASSWORD").getOrElse(""))
    ignoreFailures = true
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}

/**
 * `./gradlew updateEvalBaseline` (#32 FR6): runs the golden set and, when every question and type meets
 * its threshold, rewrites eval/baseline.json from it instead of comparing with it. The new baseline is
 * committed and reviewed like any other change.
 */
val updateEvalBaseline by tasks.registering(Test::class) {
    group = "verification"
    description = "Runs the golden question set and rewrites eval/baseline.json from its scores"
    val suite = testing.suites.named<JvmTestSuite>("evalTest").get()
    testClassesDirs = suite.sources.output.classesDirs
    classpath = suite.sources.runtimeClasspath
    useJUnitPlatform()
    systemProperty("eval.dir", evalDirectory.absolutePath)
    systemProperty(
        "eval.reports",
        layout.buildDirectory
            .dir("reports/eval")
            .get()
            .asFile.absolutePath,
    )
    systemProperty("eval.updateBaseline", "true")
    outputs.upToDateWhen { false }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

val reportDataRequested = gradle.startParameter.taskRequests.any { request -> "--report-data" in request.args }
if (reportDataRequested) ontologyLint { finalizedBy(enumConformanceReport) }

// `./gradlew check` (and therefore the pre-push hook and CI) runs every suite.
tasks.named("check") {
    dependsOn(
        testing.suites.named("integrationTest"),
        testing.suites.named("acceptanceTest"),
        testing.suites.named("contractTest"),
    )
}
