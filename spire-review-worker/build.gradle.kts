// spire-review-worker: consumes cs.commands, performs the side-effecting work
// (diff fetch, context stub, LLM review, idempotent comment posting) and
// publishes cs.results (TECH-STACK §1). Owns the comment_idempotency table in
// its own schema (DATA-MODEL §5, schema-per-service).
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
    implementation(project(":spire-encryption")) // decrypt the per-command SCM credential (ADR-015)
    implementation(project(":spire-diff"))
    implementation(project(":spire-http")) // forge API usage: the meter each GitHub client reports to
    implementation(project(":spire-scm-bitbucket"))
    implementation(project(":spire-scm-github"))
    implementation(project(":spire-scm-gitlab"))
    implementation(project(":spire-context-jira"))
    implementation(project(":spire-context-confluence"))
    implementation(project(":spire-context-github"))
    implementation(project(":spire-context-gitlab"))
    implementation(project(":spire-context-code"))
    implementation(project(":spire-llm"))
    // Decides which parts of a posted comment are Markdown code, so raw HTML is escaped everywhere else (SECURITY.md).
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.33.0")

    implementation("io.quarkus:quarkus-jackson")
    implementation("io.quarkus:quarkus-scheduler") // symbol-index retention sweep (ADR-026 §7.4)
    implementation("io.quarkus:quarkus-rest-jackson") // read-only context endpoint for the review detail page
    implementation("io.quarkus:quarkus-oidc") // operator auth (D10)
    implementation("io.quarkus:quarkus-messaging-kafka")
    implementation("io.quarkus:quarkus-jdbc-postgresql")
    implementation("io.quarkus:quarkus-flyway")
    implementation("io.quarkus:quarkus-config-yaml")
    implementation("io.quarkus:quarkus-smallrye-health")
    implementation("io.quarkus:quarkus-logging-json") // structured JSON logs in prod (plain console in dev/test)

    testImplementation("io.quarkus:quarkus-junit5")
    testImplementation("io.quarkus:quarkus-test-security")
    testImplementation("io.rest-assured:rest-assured")
    testImplementation("io.quarkus:quarkus-test-kafka-companion")
    testImplementation("org.wiremock:wiremock:3.13.3")
    // Declared explicitly rather than leaned on transitively via quarkus-config-yaml:
    // LlmTimeoutBudgetTest reads the real application.yml, and a platform bump that swapped the
    // YAML parser would turn that guard into a compile error at best and remove it at worst.
    testImplementation("org.yaml:snakeyaml")
    testImplementation("org.mockito:mockito-core") // version managed by the Quarkus platform BOM
}

tasks.test {
    useJUnitPlatform()
    // Mockito's bundled Byte Buddy predates JDK 25 bytecode (class-file 69) support; the
    // experimental flag lets it mock under the JDK-25 toolchain. Test-only, no runtime effect.
    systemProperty("net.bytebuddy.experimental", "true")
}

// quarkusDev runs with the module dir as CWD, but the single dev-env .env lives
// at the repo root — point dev mode there so ${POSTGRES_*} et al. resolve.
tasks.named<io.quarkus.gradle.tasks.QuarkusDev>("quarkusDev") {
    workingDirectory.set(rootProject.projectDir)
}
