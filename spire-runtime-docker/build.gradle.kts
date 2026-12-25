// spire-runtime-docker: the first RunRuntime arm. Docker has no pods, so this
// module builds the three-container run unit by hand over named volumes
// (docs/factory/RUN-TOPOLOGY.md §3). Its tests drive a real daemon.
plugins {
    java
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
    implementation(project(":spire-runtime"))
    // WithoutText: a warning next to a signed link gets the class and the stack of a failure, never its message.
    implementation(project(":spire-secrets"))

    // RunRuntimeContract: the rules every arm must obey, extended by DockerRunRuntimeIT. Test
    // scope only -- an SPI contract is not something a production consumer links against.
    testImplementation(testFixtures(project(":spire-runtime")))
    // For the one JSON line the init container writes about its own failure. Declared rather
    // than inherited through docker-java, which uses Jackson internally at implementation scope:
    // a transitive runtime dependency is not a compile classpath, and relying on one is how a
    // library upgrade becomes an unrelated compile break.
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.0")

    // Newest published 3.5.x as of 2026-09-01, verified resolvable on Maven Central. The plan
    // pinned 3.4.1, which also resolves; this arm talks to the daemon that runs untrusted agent
    // code, so it is not a place to carry an avoidable lag.
    // Declared rather than inherited through docker-java: copyArchiveFromContainer answers with a
    // TAR stream, and reading it off a transitive runtime dependency is how a library upgrade becomes
    // an unrelated compile break.
    implementation("org.apache.commons:commons-compress:1.28.0")

    implementation("com.github.docker-java:docker-java-core:3.7.1")
    implementation("com.github.docker-java:docker-java-transport-httpclient5:3.7.1")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // The ITs' shared DockerUnits builds the egress proxy image from deploy/egress, as a deployment would; handed in
    // explicitly rather than guessed from the working directory, the same property spire-agent-image uses.
    systemProperty("spire.repoRoot", rootProject.projectDir.absolutePath)
    // DockerUnits builds the model proxy image from spire-model-proxy's Dockerfile, whose context is the
    // installed distribution.
    dependsOn(":spire-model-proxy:installDist")
    // CI keeps no test report, so a failure's message (what the daemon actually returned) must reach the job log.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
