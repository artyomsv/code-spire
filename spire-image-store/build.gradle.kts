// spire-image-store: puts published tool layers on a base image without a build, and saves the result in one image
// registry or writes it as an archive (docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md).
// Framework-free, and no type of the HTTP client is in its public surface.
plugins {
    `java-library`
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
    api(project(":spire-contract")) // CheckImage and ToolBlock, the parts an image is made of
    // Which addresses a registry may have: the rule that a build store follows too. The JDK and nothing else.
    implementation(project(":spire-secrets"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    // For the DnsResolver hook, which the JDK's client does not have. The root build holds the same version.
    implementation("org.apache.httpcomponents.client5:httpclient5:5.6.4")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.wiremock:wiremock:3.13.3")
    // The real registry of ImageStoreRegistryIT, and the daemon that loads an archive there.
    testImplementation("org.testcontainers:testcontainers:2.0.5")
    // The daemon is asked as the run worker asks it, so the id that it gives an image is the one that is compared there.
    testImplementation(project(":spire-runtime"))
    testImplementation(project(":spire-runtime-docker"))
}

tasks.test {
    useJUnitPlatform()
    // CI keeps no container log, so a failure's message must reach the job log.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
