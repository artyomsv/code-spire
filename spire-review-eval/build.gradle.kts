// spire-review-eval: the API replay of tools/review-eval (review agents 2c). It runs the review worker's own prompt,
// call, cap, merge and verify code on every head of the evaluation set and writes runs/<tag>/ in the shape score.mjs
// reads. Only .github/workflows/review-eval-api.yml runs it, by hand; no service and no image ships it.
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

val quarkusPlatformGroupId: String by project
val quarkusPlatformArtifactId: String by project
val quarkusPlatformVersion: String by project

dependencies {
    // The review worker's platform, so its classes run here on the library versions they ship with.
    implementation(enforcedPlatform("$quarkusPlatformGroupId:$quarkusPlatformArtifactId:$quarkusPlatformVersion"))
    implementation(project(":spire-review-worker"))
    implementation(project(":spire-contract"))
    implementation(project(":spire-diff"))
    implementation(project(":spire-llm"))
    implementation(project(":spire-llm-catalog"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    // The worker's classes name CDI, config, logging and encryption types in their fields and annotations; the worker
    // brings them at run time.
    compileOnly("io.quarkus:quarkus-arc")
    compileOnly(project(":spire-encryption"))

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass = "dev.codespire.revieweval.ReviewEvalMain"
}

// Paths in the environment (tools/review-eval/set, ai-catalog/v1/catalog.yaml) are read from the repository root.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.test {
    useJUnitPlatform()
}
