// spire-publisher: the sidecar that gates and pushes. Plain Java with a main —
// it runs for the length of one run and needs no framework.
//
// FSL, not Apache-2.0: this is a deployable, and it is the ONLY part of a run
// unit that holds a git write credential (ADR-021, ADR-039).
plugins {
    java
    application
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":spire-workspace"))
    // The scrubber the failure lines go through; not via spire-workspace, so both callers depend on
    // the same JDK-only module rather than one inheriting the other's git library.
    implementation(project(":spire-secrets"))
    // A finished build in the build store is encrypted here, before it leaves the container.
    implementation(project(":spire-encryption"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    // JGit logs through SLF4J 1.7. With no binding it prints a three-line warning to stderr at
    // every start, which the worker's log stream then carries for every run. The publisher's
    // reporting channel is its stdout JSON lines by design (ADR-039); a logger adds nothing.
    runtimeOnly("org.slf4j:slf4j-nop:2.0.20")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    // TestAddresses: a stand-in store must be at a private address, because loopback is refused.
    testImplementation(testFixtures(project(":spire-object-store")))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass = "dev.codespire.publisher.PublisherMain"
}

tasks.test {
    useJUnitPlatform()
}
