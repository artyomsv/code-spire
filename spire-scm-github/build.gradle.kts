// GitHub adapters: DiffSource, CommentSink (and later ScmIngress) — the
// SCM-MAPPING.md §GitHub column made real. Framework-free library (JDK
// HttpClient + Jackson); CDI wiring happens in the service that hosts it.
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
    api(project(":spire-contract"))
    implementation(project(":spire-diff"))
    implementation(project(":spire-http"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    implementation("org.yaml:snakeyaml:2.5")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.wiremock:wiremock:3.13.2")
    testImplementation("org.mockito:mockito-core:5.25.0")
}

tasks.test {
    useJUnitPlatform()
    // Mockito 5.14.2's bundled Byte Buddy predates official Java 25 support;
    // this flag tells it to proceed on the (newer, compatible-in-practice) class format.
    systemProperty("net.bytebuddy.experimental", "true")
}
