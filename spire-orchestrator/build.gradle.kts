// spire-orchestrator: the domain brain after the P1 split (TECH-STACK §1) —
// ReviewLifecycle decider + sagas, OWNS the event store, drives the pipeline
// over cs.* topics, and serves the operator timeline dashboard.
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
    implementation(project(":spire-secrets"))
    implementation(project(":spire-workspace")) // reuse the immutable publisher protected-path floor
    implementation(project(":spire-worksource-github"))
    implementation(project(":spire-worksource-jira"))
    implementation(project(":spire-worksource-gitlab"))
    implementation(project(":spire-diff")) // prompt sample preview: render a real review's diff like the worker does
    implementation(project(":spire-llm")) // prompt sample preview: PromptRenderer (real clipping/fencing)
    implementation(project(":spire-llm-catalog")) // the public model catalog: parse, validate, resolve
    implementation(project(":spire-encryption")) // AES-GCM encryption at rest (ADR-009 / ADR-015)
    implementation(project(":spire-object-store")) // build storage: check and test the S3 settings
    implementation(project(":spire-check-tools")) // the tools of a check: the catalog and the rules for a list
    implementation(project(":spire-image-store")) // image registries: check an address and test a login
    implementation(project(":spire-http")) // forge API usage: the meter each GitHub client reports to
    implementation(project(":spire-scm-bitbucket")) // read-only: fetch PR metadata for manual register
    implementation(project(":spire-scm-github")) // read-only: fetch PR metadata for manual register
    implementation(project(":spire-scm-gitlab")) // read-only: fetch PR metadata for manual register
    implementation(project(":spire-context-jira")) // context preview: resolve a ticket for the Settings test
    implementation(project(":spire-context-confluence")) // context preview: resolve a page for the Settings test
    implementation(project(":spire-context-github")) // context preview: resolve an issue/PR for the Settings test
    implementation(project(":spire-context-gitlab")) // context preview: resolve an issue/MR/epic for the Settings test

    implementation("io.quarkus:quarkus-rest-jackson")
    implementation("io.quarkus:quarkus-oidc") // operator auth (D10)
    implementation("io.quarkus:quarkus-websockets-next")
    implementation("io.quarkus:quarkus-messaging-kafka")
    implementation("io.quarkus:quarkus-jdbc-postgresql")
    implementation("io.quarkus:quarkus-flyway")
    implementation("io.quarkus:quarkus-config-yaml")
    implementation("io.quarkus:quarkus-smallrye-health")
    implementation("io.quarkus:quarkus-scheduler") // due-retry sweeper: the review backoff waits in the DB, not on a thread
    implementation("io.quarkus:quarkus-logging-json") // structured JSON logs in prod (plain console in dev/test)

    testImplementation("io.quarkus:quarkus-junit5")
    testImplementation("io.quarkus:quarkus-test-security")
    testImplementation("io.quarkus:quarkus-test-kafka-companion")
    testImplementation("io.rest-assured:rest-assured")
    testImplementation("org.wiremock:wiremock:3.13.3")
    testImplementation("org.apache.httpcomponents.client5:httpclient5:5.6.4") // RegistryTransportLogTest: what the client of an image registry logs
    testImplementation(testFixtures(project(":spire-object-store")))
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.flywaydb:flyway-database-postgresql")
}

tasks.test {
    useJUnitPlatform()
    // FactoryDrainQueryIT, GuideStatementsIT, GuideLostHostIT and GuideHiddenItemsIT run the SQL that these files print, so a changed statement must run the tests again.
    inputs.file(rootProject.layout.projectDirectory.file("docs/HISTORY.md")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rootProject.layout.projectDirectory.file("deploy/README.md")).withPathSensitivity(PathSensitivity.RELATIVE)
    // GuideDatabase makes the tables of the run worker from its own migrations.
    inputs.dir(rootProject.layout.projectDirectory.dir("spire-run-worker/src/main/resources/db/migration"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Run only inside the worker's real-container journey proof, under its Docker task lock.
    exclude("**/WorkItemRunJourneyDriver.class")
    val pathVariable = System.getenv().keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
    environment(pathVariable, javaLauncher.get().executablePath.asFile.parent + System.getProperty("path.separator") + System.getenv(pathVariable))
    // Recovery tests kill and restart the actual packaged scanner on isolated Dev Services.
    dependsOn("quarkusBuild")
    systemProperty("spire.test.packaged-app", layout.buildDirectory.file("quarkus-app/quarkus-run.jar").get().asFile.absolutePath)
    // CI runs this suite on three runners at once (ci.yml, the services-orchestrator job): with
    // -PtestShard=<k>/<n> this run keeps only the test classes whose top-level class name hashes to
    // k-1 modulo n, so the n runs together cover every class exactly once. A nested class goes with
    // its top-level class. Without the property every class runs, as before.
    providers.gradleProperty("testShard").orNull?.let { shard ->
        val parts = shard.split("/").mapNotNull(String::toIntOrNull)
        require(parts.size == 2 && parts[1] >= 1 && parts[0] in 1..parts[1]) {
            "testShard must be <k>/<n> with 1 <= k <= n, got '$shard'"
        }
        val (index, count) = parts
        exclude { element ->
            !element.isDirectory && element.name.endsWith(".class") &&
                Math.floorMod(
                    element.relativePath.pathString.removeSuffix(".class").substringBefore('$').hashCode(),
                    count,
                ) != index - 1
        }
    }
}

// The bundled model catalog: the copy the app uses before its first fetch, on a new database, and
// alone when spire.llm.catalog.url is `none`. Read from the classpath as llm-catalog/catalog.yaml.
tasks.processResources {
    from(rootProject.file("ai-catalog/v1/catalog.yaml")) {
        into("llm-catalog")
    }
}

// quarkusDev runs with the module dir as CWD, but the single dev-env .env lives
// at the repo root — point dev mode there so ${POSTGRES_*} et al. resolve.
tasks.named<io.quarkus.gradle.tasks.QuarkusDev>("quarkusDev") {
    workingDirectory.set(rootProject.projectDir)
}
