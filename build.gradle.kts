import java.util.concurrent.TimeUnit

/*
 * The release version, when a build is given one: the root Dockerfile passes -PspireVersion from its
 * SPIRE_VERSION build arg, which release.yml sets to the tag and docker.yml to 0.0.0-edge.<sha7>.
 * Quarkus logs quarkus.application.version, which defaults to this, so without it every image said
 * 0.1.0-SNAPSHOT at startup whatever its tag. Absent or blank (a local or dev build), it stays
 * 0.1.0-SNAPSHOT. DockerImagesReportTheirVersionTest holds the Dockerfile and both workflows to it.
 */
val spireVersion: String = providers.gradleProperty("spireVersion").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: "0.1.0-SNAPSHOT"

allprojects {
    group = "dev.codespire"
    version = spireVersion
}

/**
 * Versions forced ahead of the Quarkus platform because the platform's choice carries a published
 * advisory and no platform release yet contains the fix.
 *
 * Most of what the 2026-08 Trivy sweep flagged is not here, because the better lever was the platform
 * itself: 3.37.1 -> 3.38.1 closes netty (CVE-2026-55831 and eight siblings), PostgreSQL
 * (CVE-2026-54291) and OpenTelemetry (CVE-2026-45292). Each of those ships as a stack whose modules
 * must move together — thirty-odd netty artifacts, the whole `io.opentelemetry` group — and Quarkus
 * imports its BOM with `enforcedPlatform`, so overriding one coordinate by hand means overriding all
 * of them and hoping the combination was tested. Upstream already did that work and published it as
 * a platform release.
 *
 * These have no such release yet. As of 2026-10-28 no Quarkus platform up to 3.40.1 carries any of
 * these fixes (3.40.1 selects jackson 2.21.7, lz4-java 1.11.1, snappy-java 1.1.10.8):
 *
 *  - `com.fasterxml.jackson.core` 2.22.0 -> 2.22.4, now 2.23.1 (CVE-2026-54515, CVE-2026-59889, CVE-2026-19032,
 *    CVE-2026-68497, CVE-2026-83557, CVE-2026-89407, CVE-2026-89425, CVE-2026-91776, CVE-2026-91777)
 *  - `at.yawk.lz4:lz4-java` 1.10.1 -> 1.11.4 (CVE-2026-59949, CVE-2026-106449..106453)
 *  - `org.xerial.snappy:snappy-java` 1.1.10.8 -> 1.1.10.12 (CVE-2026-93451, CVE-2026-108106,
 *    CVE-2026-116590), pulled in by kafka-clients
 *  - `org.bouncycastle` bc*-jdk18on 1.84 -> 1.85 (CVE-2026-8763, CVE-2026-13506), all three together
 *  - `org.apache.httpcomponents.client5:httpclient5` 5.6.1 -> 5.7 (CVE-2026-64607, fixed in 5.6.3), via docker-java and
 *    spire-object-store. Never set this below what the AWS SDK there declares (5.6.4)
 *  - `com.google.guava:guava` 33.6.0-jre -> 33.7.2-jre (CVE-2026-102554)
 *    (these three were found by Trivy in the run-worker image on 2026-11-24)
 *  - `org.apache.httpcomponents.core5` httpcore5 and httpcore5-h2 5.4.3 -> 5.5.1, no advisory: httpclient5 5.7 is built
 *    on 5.5.1 and uses classes that 5.4.3 does not have. Move these two together with httpclient5
 *
 * Jackson is aligned as a whole release, not per artifact: every `com.fasterxml.jackson*` module
 * resolves to `jacksonRelease`, and jackson-annotations (which versions only on a minor) to
 * `jacksonAnnotations`. Forcing only core and databind left the service BOM's jdk8, jsr310,
 * parameter-names and yaml modules one minor behind databind.
 * Dependabot does not edit these two values. A Jackson bump must change them together with every
 * module declaration, or the force pins the module declarations back down (dependabot.yml groups them).
 *
 * Remove an entry once the platform catches up. A force does not go quiet when it becomes
 * unnecessary — it starts pinning the version DOWN. `./gradlew :spire-orchestrator:dependencyInsight
 * --configuration runtimeClasspath --dependency <name>` shows what actually resolved.
 */
val jacksonRelease = "2.23.1"
val jacksonAnnotations = "2.23"

val advisoryOverrides = mapOf(
    "at.yawk.lz4:lz4-java" to "1.11.4",
    "org.xerial.snappy:snappy-java" to "1.1.10.12",
    "org.bouncycastle:bcprov-jdk18on" to "1.85",
    "org.bouncycastle:bcpkix-jdk18on" to "1.85",
    "org.bouncycastle:bcutil-jdk18on" to "1.85",
    "org.apache.httpcomponents.client5:httpclient5" to "5.7",
    "org.apache.httpcomponents.core5:httpcore5" to "5.5.1",
    "org.apache.httpcomponents.core5:httpcore5-h2" to "5.5.1",
    "com.google.guava:guava" to "33.7.2-jre",
)

subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            advisoryOverrides["${requested.group}:${requested.name}"]?.let { fixed ->
                useVersion(fixed)
                because("held ahead of the Quarkus platform for a published advisory; see advisoryOverrides")
            }
            if (requested.group.startsWith("com.fasterxml.jackson")) {
                useVersion(if (requested.name == "jackson-annotations") jacksonAnnotations else jacksonRelease)
                because("one Jackson release across every module; the core pair carries published advisories")
            }
        }
    }
}

/**
 * Reaps the throwaway Postgres containers Quarkus Dev Services boots for `@QuarkusTest`.
 *
 * Nothing else does. Those containers are labelled `io.quarkus.devservice.launch-mode=TEST` but
 * carry no `org.testcontainers.sessionId`, so Testcontainers' Ryuk reaper — the sidecar that kills
 * containers when the test JVM's socket drops — does not own them, and they are created with
 * `AutoRemove=false`, so Docker will not drop them on stop either. Removal depends entirely on an
 * in-JVM shutdown that does not survive a killed daemon or a cancelled run. Left alone they
 * accumulate roughly one per test JVM per build.
 *
 * The snapshot is taken when the first test task starts and is exact here: every `@QuarkusTest`
 * boots its Dev Services inside the test JVM, i.e. strictly after that point, so everything this
 * build created shows up in the diff. Containers that already existed are never touched — neither a
 * concurrent build's nor a `quarkusDev` session's, the latter being labelled DEV rather than TEST.
 * If the snapshot were ever taken late the container would be left behind rather than a stranger's
 * killed: the failure direction is a leak, not a broken run.
 */
abstract class DevServicesReaper : BuildService<BuildServiceParameters.None>, AutoCloseable {

    private val preexisting: Set<String> = testModeContainers()

    override fun close() {
        remove(testModeContainers() - preexisting)
    }

    companion object {

        private const val TEST_MODE_LABEL = "io.quarkus.devservice.launch-mode=TEST"

        private val logger = Logging.getLogger(DevServicesReaper::class.java)

        fun testModeContainers(): Set<String> =
            docker(listOf("ps", "--all", "--quiet", "--filter", "label=$TEST_MODE_LABEL"))
                .lineSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .toSet()

        /** `--volumes` matters: each container owns an anonymous volume that otherwise orphans. */
        fun remove(containerIds: Collection<String>) {
            if (containerIds.isEmpty()) return
            docker(listOf("rm", "--force", "--volumes") + containerIds)
            logger.lifecycle("Removed ${containerIds.size} Quarkus Dev Services container(s).")
        }

        /**
         * Never fails the build. No Docker on the PATH is a normal state for a source-only build,
         * and a reaper that breaks `./gradlew compileJava` would be worse than the leak it fixes.
         */
        private fun docker(args: List<String>): String =
            try {
                val process = ProcessBuilder(listOf("docker") + args)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().readText()
                if (process.waitFor(60, TimeUnit.SECONDS)) output else "".also { process.destroyForcibly() }
            } catch (e: Exception) {
                logger.info("Dev Services reaper: `docker ${args.first()}` unavailable — $e")
                ""
            }
    }
}

val devServicesReaper =
    gradle.sharedServices.registerIfAbsent("devServicesReaper", DevServicesReaper::class) {}

/**
 * The one real Docker daemon, held by one test task at a time.
 *
 * `org.gradle.parallel=true` plus a `testServices` over five modules put `spire-runtime-docker` and
 * `spire-run-worker` on the same daemon at the same moment, and `DockerRunRuntimeIT` failed two
 * cases that both read as container-lifecycle bugs: "no such container" on an inspect, and a destroy
 * that removed nothing. Run alone the same suite passed 15 of 15, twice. A red that impersonates the
 * exact defect the code under test exists to prevent is dearer than the parallelism it buys.
 *
 * A shared service rather than `org.gradle.parallel=false`, because only these tasks contend: the
 * other three service modules boot their own Dev Services containers and are free to run alongside
 * anything. `DockerTestsAreSerialisedTest` asserts both halves -- including, against gradle.properties,
 * that parallelism is on at all -- and derives the list below from the
 * test sources rather than trusting it — a module that starts driving the daemon and forgets to
 * declare itself fails the build instead of flaking months later.
 */
abstract class DockerDaemonLock : BuildService<BuildServiceParameters.None>

val dockerDaemonLock =
    gradle.sharedServices.registerIfAbsent("dockerDaemonLock", DockerDaemonLock::class) {
        maxParallelUsages.set(1)
    }

/**
 * Modules whose TESTS talk to the daemon directly — creating, inspecting, exec'ing or destroying
 * containers. Not "modules that use Docker": every service module boots Dev Services containers, and
 * serialising those would be the slow fix this service exists to avoid.
 *
 * `spire-e2e` is here although it runs in the nightly tier and so never meets `testServices` in CI.
 * The lock is about the daemon, not about a tier, and a local run of both tiers is precisely the
 * case a tier-shaped rule would miss.
 */
val dockerDrivingModules = listOf(
    "spire-runtime-docker",
    "spire-run-worker",
    "spire-e2e",
    // The conformance checker starts a container per probe against the reference image.
    "spire-agent-image",
    // Loads the archive of a check image into the daemon.
    "spire-image-store",
)

subprojects {
    tasks.withType<Test>().configureEach {
        usesService(devServicesReaper)
        // Force instantiation, which is what takes the snapshot: a service Gradle never creates is
        // a service Gradle never closes.
        doFirst { devServicesReaper.get() }

        if (project.name in dockerDrivingModules) {
            usesService(dockerDaemonLock)
        }
    }
}

/** Sweeps leftovers a killed build never got to reap. Safe while no test JVM is running. */
tasks.register("cleanDevServices") {
    group = "build"
    description = "Removes every leftover Quarkus Dev Services test container and its volume."
    doLast { DevServicesReaper.remove(DevServicesReaper.testModeContainers()) }
}

/**
 * The three CI test tiers, split by what a module's tests OWN.
 *
 * `fastTestModules` run on a bare JVM. `serviceTestModules` is defined by what its tests OWN, not by
 * what they are: a module belongs here when its tests BOOT the thing they talk to. For the three
 * deployables that is Postgres and Kafka through Quarkus Dev Services; for `spire-runtime-docker` it
 * is the containers it creates on a real daemon, whose behaviour — whether a read-only bind is
 * actually read-only — is precisely what a fake would get wrong. Either way they need Docker and are
 * the slow half of the suite, so CI runs them as their own job rather than making a typo fix wait.
 *
 * `e2eTestModules` is not simply "even slower". A service test BOOTS what it talks to, so it is
 * hermetic and belongs on the PR path; an e2e test is HANDED a running stack and a containerised
 * GitLab, so it can only run where one exists. That is the line between the second tier and the
 * third, and it is why the third is nightly.
 *
 * Declared here rather than as a list of module paths inside a workflow file for two reasons. It stays
 * runnable locally — `./gradlew testFast` is the pre-commit loop — and `TestTierCoverageTest` in
 * spire-arch can read it, so a module that joins neither tier fails the build instead of being
 * silently tested by nothing while CI reports green.
 */
val fastTestModules = listOf(
    "spire-contract",
    // Its tests boot nothing: the git library is exercised against a temporary on-disk repository,
    // which is a bare JVM by the rule this list states. It was in the service tier by proximity to
    // the run unit it ships inside, which is not the criterion.
    "spire-publisher",
    // A plain-JDK HTTP service tested in-process against a JDK HttpServer upstream; boots nothing.
    "spire-model-proxy",
    "spire-arch",
    "spire-encryption",
    "spire-diff",
    "spire-http",
    "spire-llm",
    "spire-llm-catalog",
    "spire-check-tools",
    "spire-scm-bitbucket",
    "spire-scm-github",
    "spire-scm-gitlab",
    "spire-context-jira",
    "spire-context-confluence",
    "spire-context-github",
    "spire-context-gitlab",
    "spire-context-code",
    "spire-harness",
    "spire-harness-codex",
    "spire-harness-claude-code",
    "spire-secrets",
    "spire-workspace",
    "spire-worksource",
    "spire-worksource-github",
    "spire-worksource-jira",
    "spire-worksource-gitlab",
    "spire-runtime",
)

val serviceTestModules = listOf(
    // Its clause LOGIC is tested against a fake probe and needs nothing; its reference-image
    // check drives a real daemon, and a conformance checker whose own reference image is never
    // checked is the shape this repository keeps finding. Service tier, and the Docker lock.
    "spire-agent-image",
    "spire-runtime-docker",
    // Its client is tested against a real S3-compatible server in a container.
    "spire-object-store",
    // Its client is tested against a real registry in a container, and its archive is loaded into the real daemon.
    "spire-image-store",
    "spire-run-worker",
    "spire-gateway",
    "spire-orchestrator",
    "spire-review-worker",
    // Its tests boot nothing, but it compiles against spire-review-worker, which only this tier builds: in testFast it
    // would add the worker's whole compile to the fast job. Runs in testServicesRest, beside the worker.
    "spire-review-eval",
)

/**
 * Modules whose tests drive a RUNNING packaged stack (deploy/compose.yml plus deploy/compose.e2e.yml)
 * rather than booting their own dependencies. They start nothing: a stack that is not up is a fast,
 * loud failure, not a five-minute wait behind a GitLab boot.
 *
 * CI runs this tier nightly, never on the PR path — see .github/workflows/e2e.yml and
 * docs/superpowers/specs/2026-08-29-gitlab-e2e-suite-design.md.
 */
val e2eTestModules = listOf(
    "spire-e2e",
)

/**
 * The fourth tier: modules whose tests run against a real Kubernetes cluster that CI starts (kind, with a
 * CNI that enforces network policy). The job, not the build, owns the cluster, so these tests cannot run
 * in the service tier, which boots its own dependencies and needs nothing handed in.
 */
val kubernetesTestModules = listOf(
    "spire-runtime-k8s",
)

tasks.register("testFast") {
    group = "verification"
    description = "Runs every module whose tests need no Docker. The fast half of CI."
    dependsOn(fastTestModules.map { ":$it:test" })
}

tasks.register("testServices") {
    group = "verification"
    description = "Runs the four deployables plus spire-runtime-docker and spire-agent-image " +
            "(Dev Services: Postgres + Kafka; the last two also drive a real daemon)."
    dependsOn(serviceTestModules.map { ":$it:test" })
}

/*
 * CI splits the service tier over several runners (ci.yml): one job for the modules that drive the
 * Docker daemon, three for spire-orchestrator (-PtestShard, see its build file), one for the rest.
 * The rest is derived, so a module added to serviceTestModules is tested by CI without a workflow
 * edit. `testServices` above stays the one task that runs the whole tier, locally and anywhere else.
 */
val dockerServiceTestModules = listOf("spire-runtime-docker", "spire-agent-image")
val shardedServiceTestModules = listOf("spire-orchestrator")
require(serviceTestModules.containsAll(dockerServiceTestModules + shardedServiceTestModules)) {
    "every CI part of the service tier must be in serviceTestModules"
}

tasks.register("testServicesDocker") {
    group = "verification"
    description = "The part of testServices whose tests drive the Docker daemon itself. CI runs it on its own runner."
    dependsOn(dockerServiceTestModules.map { ":$it:test" })
}

tasks.register("testServicesRest") {
    group = "verification"
    description = "testServices without the Docker-driving modules and without spire-orchestrator, which CI shards."
    dependsOn((serviceTestModules - dockerServiceTestModules - shardedServiceTestModules).map { ":$it:test" })
}

tasks.register("testKubernetes") {
    group = "verification"
    description = "Runs the tests that drive a real Kubernetes cluster (kind with a policy-enforcing CNI). " +
            "Needs a kubeconfig and the test images loaded; CI's kubernetes job provides both."
    dependsOn(kubernetesTestModules.map { ":$it:test" })
    // The run worker is a service module; only its tests tagged kind need the cluster.
    dependsOn(":spire-run-worker:kindTest")
}

tasks.register("testE2e") {
    group = "verification"
    description = "Drives a running packaged stack + containerised GitLab. Nightly; needs the stack up."
    dependsOn(e2eTestModules.map { ":$it:test" })
}
