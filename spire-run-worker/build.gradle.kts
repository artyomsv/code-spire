// spire-run-worker: consumes cs.run-commands, creates the three-container run
// unit, streams its two log channels, and publishes cs.run-results.
//
// It performs NO git and holds NO filesystem (ADR-039). That is what makes it
// stateless, and therefore what lets any replica salvage any run rather than
// only the one that started it.
plugins {
    java
    id("io.quarkus")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// Compile the same polling-thread recovery in each service with Kafka inputs.
sourceSets.main { java.srcDir(rootProject.file("kafka/src/main/java")) }
sourceSets.main { java.srcDir(rootProject.file("kafka/health/src/main/java")) }
sourceSets.test { java.srcDir(rootProject.file("kafka/health/src/test/java")) }

repositories {
    mavenCentral()
}

val quarkusPlatformGroupId: String by project
val quarkusPlatformArtifactId: String by project
val quarkusPlatformVersion: String by project

dependencies {
    implementation(enforcedPlatform("$quarkusPlatformGroupId:$quarkusPlatformArtifactId:$quarkusPlatformVersion"))
    implementation(project(":spire-contract"))
    implementation(project(":spire-encryption")) // decrypt the per-command credentials (ADR-015)
    implementation(project(":spire-harness"))
    implementation(project(":spire-harness-codex"))
    implementation(project(":spire-harness-claude-code"))
    implementation(project(":spire-runtime"))
    implementation(project(":spire-runtime-docker"))
    // The Kubernetes arm (M5) and its client; the extension supplies the KubernetesClient bean, asked for only when
    // spire.run.runtime is kubernetes.
    implementation(project(":spire-runtime-k8s"))
    implementation("io.quarkus:quarkus-kubernetes-client")
    // SecretScrub: one credential scrubber, shared with the publisher. A module of its own and
    // not spire-workspace, which is where it first landed -- that module exposes JGit as api, so
    // depending on it put org.eclipse.jgit on this worker's classpath, and this worker runs no git
    // (ADR-039). spire-arch's RunWorkerRunsNoGitTest enforces that it takes NOTHING from
    // spire-workspace; spire-secrets carries the JDK and nothing else.
    implementation(project(":spire-secrets"))
    implementation(project(":spire-image-store")) // make the image of a check that has tools
    implementation(project(":spire-object-store")) // is a finished build in its build store, and delete it later

    implementation("io.quarkus:quarkus-jackson")
    implementation("io.quarkus:quarkus-messaging-kafka")
    implementation("io.quarkus:quarkus-jdbc-postgresql")
    implementation("io.quarkus:quarkus-scheduler") // the lease heartbeat: a live run must not read as an orphan
    implementation("io.quarkus:quarkus-flyway")
    implementation("io.quarkus:quarkus-config-yaml")
    implementation("io.quarkus:quarkus-smallrye-health")
    implementation("io.quarkus:quarkus-oidc") // operator auth on the HTTP surface, as every deployable (ADR-022)
    implementation("io.quarkus:quarkus-rest-jackson") // the /rw/auth session endpoints every deployable exposes
    implementation("io.quarkus:quarkus-logging-json") // structured JSON logs in prod

    testImplementation("io.quarkus:quarkus-junit5")
    testImplementation("io.rest-assured:rest-assured")
    testImplementation("org.mockito:mockito-core")
    // KindRuntime: the Kubernetes arm on the kind cluster, for the tests tagged kind.
    testImplementation(testFixtures(project(":spire-runtime-k8s")))
    testImplementation(testFixtures(project(":spire-object-store")))
    // PostgresByHand: a kind test runs no application, so no Dev Service gives it a database.
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    testImplementation("org.apache.httpcomponents.client5:httpclient5:5.6.4") // RegistryTransportLogTest: what that client logs
    testImplementation("io.quarkus:quarkus-test-security")
    testImplementation("io.quarkus:quarkus-test-kafka-companion")
}

// quarkusDev runs with the module dir as CWD, but the single dev-env .env lives
// at the repo root -- point dev mode there so ${POSTGRES_*} et al. resolve.
tasks.named<io.quarkus.gradle.tasks.QuarkusDev>("quarkusDev") {
    workingDirectory.set(rootProject.projectDir)
}

tasks.test {
    // Tests tagged kind need a Kubernetes cluster. They run only in kindTest.
    useJUnitPlatform {
        excludeTags("kind")
    }
    // The chart counts its quota with this file, and a test compares it with the code. Undeclared, an edit to it would
    // report a cached PASS.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/helm/spire/files/unit-sizes.yaml"))
        .withPropertyName("chartUnitSizes")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // RunAckBudgetShippedTest compares the chart's drain time with the longest run.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/helm/spire/values.yaml"))
        .withPropertyName("chartValues")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The same test holds the numbers of the guide.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/README.md"))
        .withPropertyName("deployGuide")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // DrainTimeTest compares the chart's longest drain with the worker's.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/helm/spire/templates/run-worker.yaml"))
        .withPropertyName("chartRunWorker")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // TestBrokerTest compares their broker with the one of the tests.
    inputs.files(listOf("deploy/compose.yml", "deploy/compose.ghcr.yml").map { rootProject.layout.projectDirectory.file(it) })
        .withPropertyName("shippedBroker")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // TestImages builds an agent from this script. Undeclared, a change to it takes the old result from the cache.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/agent/spire-agent-entrypoint.sh"))
        .withPropertyName("agentEntrypoint")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // DrainScriptTest runs it.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/run-worker/spire-drain.sh"))
        .withPropertyName("drainScript")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Each stop of the worker needs an application of its own (WorkerStopCase), and the clients of a stopped
    // application outlive it. Gradle's 512 MB were full at the third application.
    maxHeapSize = "2g"
    // Fixed child-JVM commands resolve the same JDK selected for this Test task.
    val pathVariable = System.getenv().keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
    environment(pathVariable, javaLauncher.get().executablePath.asFile.parent + System.getProperty("path.separator") + System.getenv(pathVariable))
    // M0WalkingSkeletonTest builds spire-publisher:latest from the installed distribution and the
    // two test images from src/test/docker, so it needs the distribution and the repository root.
    dependsOn(":spire-publisher:installDist")
    // A separate plain JVM consumes actual worker results with the production charge ledger.
    // This is test execution wiring, not an application dependency between deployables.
    dependsOn(":spire-orchestrator:testClasses")
    doFirst {
        val classpathFile = layout.buildDirectory.file("test-support/orchestrator-classpath.txt").get().asFile
        classpathFile.parentFile.mkdirs()
        classpathFile.writeText(project(":spire-orchestrator")
            .extensions.getByType<SourceSetContainer>()["test"].runtimeClasspath.asPath)
        systemProperty("spire.orchestratorTestClasspathFile", classpathFile.absolutePath)
        val workerClasspath = layout.buildDirectory.file("test-support/worker-classpath.txt").get().asFile
        workerClasspath.writeText(sourceSets["test"].runtimeClasspath.asPath)
        systemProperty("spire.workerTestClasspathFile", workerClasspath.absolutePath)
    }
    systemProperty("spire.repoRoot", rootDir.absolutePath)
}

tasks.register<Test>("kindTest") {
    group = "verification"
    description = "Runs the launcher on a real Kubernetes cluster (kind). Part of testKubernetes."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    // By name too, not by the tag alone: Quarkus builds an application for each @QuarkusTest profile it is handed,
    // before the tag filter drops the class. KindTestsAreNamedForTheirTaskTest refuses a tagged class of another name.
    include("**/*OnKindIT.class")
    useJUnitPlatform {
        includeTags("kind")
    }
    // TestImages builds the git origin from this module's own files.
    systemProperty("spire.repoRoot", rootDir.absolutePath)
    // A tag filter that matches nothing must fail the job, not pass it with zero tests.
    failOnNoDiscoveredTests = true
    // The CI cluster has one node, with no room for both suites' pods at once.
    mustRunAfter(":spire-runtime-k8s:test")
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
