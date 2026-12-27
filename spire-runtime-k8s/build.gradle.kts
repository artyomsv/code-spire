// spire-runtime-k8s: the Kubernetes RunRuntime arm. It places a run unit as two pods (a proxy pod and a unit pod)
// under default-deny network policy (docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md).
// Framework-free like spire-runtime: the fabric8 client is a plain library, not the Quarkus extension.
// Its tests run against a real cluster (kind) in the kubernetesTestModules tier.
plugins {
    java
    // KindCluster and KindRuntime: the run worker's own kind test (NewHarnessOnKindIT) places its units with them.
    `java-test-fixtures`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

// The Quarkus platform the run worker imports. It manages io.fabric8:kubernetes-client and
// io.fabric8:kubernetes-server-mock (7.8.0 in quarkus-bom 3.38.3), so this arm and the run worker
// share one client version line.
val quarkusPlatformGroupId: String by project
val quarkusPlatformArtifactId: String by project
val quarkusPlatformVersion: String by project

dependencies {
    implementation(project(":spire-runtime"))
    // SealedEnvelope: the sign-in pod's courier seals its result to a key only this arm holds (M5 slice 5).
    implementation(project(":spire-secrets"))
    implementation(platform("$quarkusPlatformGroupId:$quarkusPlatformArtifactId:$quarkusPlatformVersion"))
    implementation("io.fabric8:kubernetes-client")
    // FetchFailureReport reads the clone's JSON failure line; the version comes from the platform.
    implementation("com.fasterxml.jackson.core:jackson-databind")
    // A warning's context goes into the MDC as fields (observability-and-logging.md). A facade, not a framework: the
    // fabric8 client logs through it already, and in the run worker it is bound to the JSON log.
    implementation("org.slf4j:slf4j-api")

    testFixturesImplementation(project(":spire-runtime"))
    testFixturesImplementation(platform("$quarkusPlatformGroupId:$quarkusPlatformArtifactId:$quarkusPlatformVersion"))
    testFixturesImplementation("io.fabric8:kubernetes-client")

    // RunRuntimeContract: the rules every arm must obey. Test scope only.
    testImplementation(testFixtures(project(":spire-runtime")))
    testImplementation("io.fabric8:kubernetes-server-mock")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // Tests tagged open-cluster need a cluster that enforces no network policy. They run only in
    // openClusterTest, against a second cluster. The one tagged two-nodes fills a node, so it runs in twoNodeTest,
    // on a cluster where no other test waits for that node.
    useJUnitPlatform {
        excludeTags("open-cluster", "two-nodes")
    }
    // The chart counts its quota with this file, and a test compares it with the code. Undeclared, an edit to it would
    // report a cached PASS.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/helm/spire/files/unit-sizes.yaml"))
        .withPropertyName("chartUnitSizes")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // CI keeps no test report, so a failure's message must reach the job log.
    // A tag filter that matches nothing must fail the job, not pass it with zero tests.
    failOnNoDiscoveredTests = true
    // The kind tests spend most of their time waiting for pods, so three JVMs share the one cluster. Forks, not
    // JUnit's in-JVM parallelism: each fork has its own static client and canary proof (KindCluster). Every test
    // works in its own random namespace; the one shared object, the canary in test-canary, is created idempotently
    // across processes and never deleted by a test.
    maxParallelForks = 3
    // One class, KubernetesRunRuntimeIT, holds about 15 minutes of waiting on its own, more than all the others
    // together, so forks alone leave it as the long pole. JUnit may run a class's methods on four threads, but only a
    // class that asks with @Execution(CONCURRENT) does; every other class keeps the default, one method at a time.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "same_thread")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "4")
    // The parallelism alone is no limit: for each test that blocks, the pool adds a thread, up to 256 more. Every test
    // here blocks on a pod, so they all started at once and the one node had no CPU left for their pods.
    systemProperty("junit.jupiter.execution.parallel.config.fixed.max-pool-size", "4")
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register<Test>("openClusterTest") {
    group = "verification"
    description = "Runs the tests that need a cluster whose CNI enforces no network policy."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("open-cluster")
    }
    // A tag filter that matches nothing must fail the job, not pass it with zero tests.
    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register<Test>("twoNodeTest") {
    group = "verification"
    description = "Runs the test that needs a cluster with two nodes: a unit whose first node is full."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("two-nodes")
    }
    // A tag filter that matches nothing must fail the job, not pass it with zero tests.
    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
