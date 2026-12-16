// spire-workspace: the publisher's git library. Clone bare, fetch the agent's
// bundle, diff it against the base, push the gated sha. It runs in the
// PUBLISHER image, never in the worker — the worker holds no filesystem and
// runs no git at all (ADR-039, docs/factory/RUN-TOPOLOGY.md).
plugins {
    // java-library, so JGit can be an `api` dependency rather than `implementation`.
    // PublishRepo declares GitAPIException on three methods, so the type is part of this
    // module's public surface: a consumer cannot compile against it without JGit on its
    // own compile classpath. Declaring it `implementation` would compile here and fail
    // at every call site instead.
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
    // JGit rather than shelling out: the publisher image then needs no git binary, and
    // clone/fetch-bundle/diff/push are testable in-process against a local origin with no network.
    //
    // JGit 8.0 since 2026-12-16 (7.x before), verified resolvable on Maven Central. The plan pinned
    // 7.1.0.202411261347-r, which also resolves — but it is nine months older, and this dependency
    // parses a bundle an agent wrote, so it is the last place to carry an avoidable lag.
    api("org.eclipse.jgit:org.eclipse.jgit:8.0.0.202612020050-r")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
