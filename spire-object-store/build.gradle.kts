// spire-object-store: a small client for one S3-compatible bucket, for finished builds that wait
// (docs/DECISIONS.md, ADR-053). Framework-free, and no type of the AWS SDK is in its public surface: the SDK is
// an `implementation` dependency, so a consumer cannot even name one.
//
// Not the BlobStore port of spire-contract, which holds review context in Postgres.
plugins {
    `java-library`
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

val awsSdkVersion = "2.61.1"

dependencies {
    // Which addresses a store may have: the rule that the publisher follows too. The JDK and nothing else.
    implementation(project(":spire-secrets"))
    implementation("software.amazon.awssdk:s3:$awsSdkVersion") {
        // The async HTTP client. Nothing here is async, and it would bring a second netty stack to the services.
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:apache5-client:$awsSdkVersion")
    // For the DnsResolver hook. Declared rather than inherited; the root build holds the same version.
    implementation("org.apache.httpcomponents.client5:httpclient5:5.6.4")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.wiremock:wiremock:3.13.2")

    // The real S3-compatible server that the tests of this module and of the later build storage tasks share.
    testFixturesApi("org.testcontainers:testcontainers:2.0.5")
    testFixturesImplementation("software.amazon.awssdk:s3:$awsSdkVersion") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
}

tasks.test {
    useJUnitPlatform()
    // CI keeps no container log, so a failure's message must reach the job log.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
