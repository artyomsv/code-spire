// Architecture invariants for the whole repo, enforced as tests so a violation
// fails the build instead of relying on review vigilance.
//
// Deliberately depends on NO other module: the checks read source files as text,
// which sees string literals ("gitlab") and comments — things a bytecode-level
// check (ArchUnit) cannot see. The provider-name leaks that actually caused
// cross-provider bugs were string comparisons, not type references.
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
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Test-only external library for ProductionRealmTemplateIsSafeTest; still no project-module dependency.
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
}

tasks.test {
    useJUnitPlatform()

    // Hand the repo root in explicitly rather than guessing from the working
    // directory, so the scan works the same from an IDE and from Gradle.
    systemProperty("spire.repoRoot", rootProject.projectDir.absolutePath)

    // The scanned sources are real inputs to this task. Without declaring them,
    // Gradle's up-to-date check only considers this module's own classpath — so
    // editing another module's source and re-running would report a cached PASS.
    // A silent false green is worse than no check at all.
    inputs.files(
        fileTree(rootProject.projectDir) {
            include("spire-*/src/main/java/**/*.java")
            // HarnessAndRuntimeModulesAreSeparateTest reads every module's build file, and
            // CoreIsProviderNeutralTest scans the Kubernetes arm's test sources and the chart templates.
            // Undeclared, an edit to one of them would report a cached PASS.
            include("spire-*/build.gradle.kts")
            include("spire-runtime-k8s/src/**")
            include("deploy/helm/spire/templates/**")
            // DockerTestsAreSerialisedTest scans TEST sources, because a module starts driving the
            // daemon by an edit to src/test. Undeclared, that edit changes no input of this task, so
            // Gradle reports UP-TO-DATE or FROM-CACHE — a cached PASS from the very edit the check
            // exists to catch. Measured, not assumed: with this line absent, adding a Docker-driving
            // test to another module left `:spire-arch:test` UP-TO-DATE and the guard silent.
            include("spire-*/src/test/java/**/*.java")
        }
    ).withPropertyName("scannedSources").withPathSensitivity(PathSensitivity.RELATIVE)

    // TestTierCoverageTest reads these two files as text. Undeclared, they are invisible to the
    // up-to-date check, so adding a module to settings.gradle.kts without assigning it a CI tier
    // would report a cached PASS — from the very edit the check exists to catch.
    // TestTierCoverageTest reads the first two as text, and ImageBuildSeesEveryModuleTest reads
    // settings against the Dockerfile. Undeclared, they are invisible to the up-to-date check, so
    // adding a module without assigning it a CI tier — or without copying it into the image's
    // dependency layer — would report a cached PASS from the very edit the checks exist to catch.
    inputs.files(
        rootProject.file("settings.gradle.kts"),
        rootProject.file("build.gradle.kts"),
        rootProject.file("Dockerfile"),
        rootProject.file("LICENSING.md"),
        // DockerTestsAreSerialisedTest asserts org.gradle.parallel is still on: the Docker lock is
        // only worth its cost while the build is parallel. Turning it off is a one-line edit here.
        rootProject.file("gradle.properties")
    ).withPropertyName("buildDeclarations").withPathSensitivity(PathSensitivity.RELATIVE)

    // NoCorporateEnvironmentIsBakedIntoAnImageTest reads the RUN-UNIT Dockerfiles as text.
    // Undeclared they are invisible to the up-to-date check, so adding an ENV HTTPS_PROXY to the
    // agent image would report a cached PASS from the very edit the check exists to catch --
    // the same hole the scanned-sources block above was added to close.
    inputs.files(
        rootProject.file("deploy/agent/codex/Dockerfile"),
        rootProject.file("spire-publisher/Dockerfile"),
        rootProject.file("spire-model-proxy/Dockerfile")
    ).withPropertyName("runUnitImages").withPathSensitivity(PathSensitivity.RELATIVE)

    // ContractAndCheckerAgreeTest reads the agent-image contract against the checker constants.
    // Undeclared they are invisible to the up-to-date check, so documenting a clause nothing
    // checks -- or checking one nothing documents -- would report a cached PASS from the very edit
    // the guard exists to catch.
    inputs.files(
        rootProject.file("docs/factory/AGENT-IMAGE-CONTRACT.md"),
        // The contract must document the interface this script enforces, so the script is an
        // input too: adding a required variable to it without documenting it must fail here
        // rather than report a cached pass.
        rootProject.file("deploy/agent/spire-agent-entrypoint.sh")
    ).withPropertyName("agentImageContract").withPathSensitivity(PathSensitivity.RELATIVE)

    // ModuleLicensingIsDeclaredTest reads every module LICENSE. Undeclared they are invisible to
    // the up-to-date check, and the check then reports a CACHED PASS over a licence file that was
    // just made wrong — measured, not assumed: with this block absent, restoring the exact
    // copy-paste bug the test was written for produced BUILD SUCCESSFUL.
    inputs.files(
        fileTree(rootProject.projectDir) {
            include("spire-*/LICENSE")
        }
    ).withPropertyName("moduleLicences").withPathSensitivity(PathSensitivity.RELATIVE)

    // OidcSessionsAreRenewedTest DERIVES its service list by walking the tree for application.yml
    // files that declare an OIDC client, so every one of them is a real input. Undeclared, switching
    // `refresh-expired` back off changes no input of this task, and Gradle reports UP-TO-DATE — a
    // cached PASS from the very edit the check exists to catch. The defect it guards ran for weeks
    // behind a fully green build, so a cached green here would be indistinguishable from the bug.
    inputs.files(
        fileTree(rootProject.projectDir) {
            include("spire-*/src/main/resources/application.yml")
        }
    ).withPropertyName("serviceConfiguration").withPathSensitivity(PathSensitivity.RELATIVE)

    // ProductionRealmTemplateIsSafeTest reads both realm files. Undeclared, adding a localhost URI or a
    // client secret to the template changes no input of this task, and Gradle reports a cached PASS
    // from the very edit the check exists to catch.
    inputs.files(
        fileTree(rootProject.file("deploy/keycloak")) {
            include("*.json")
        }
    ).withPropertyName("realmFiles").withPathSensitivity(PathSensitivity.RELATIVE)

    // CredentialProxyDefaultTest, RunWorkerStopGraceTest and DockerSocketMountsAreOptInTest read the packaged stacks.
    // Undeclared, a changed default or a new socket mount there would report a cached PASS.
    inputs.files(
        fileTree(rootProject.file("deploy")) {
            include("compose*.yml")
        }
    ).withPropertyName("composeFiles").withPathSensitivity(PathSensitivity.RELATIVE)

    // ApkUpgradeIsNotCachedTest DERIVES its file list by walking the tree for Dockerfiles, so every
    // Dockerfile and the docker workflow are real inputs. Undeclared, adding an image that upgrades
    // its base packages without busting the layer cache -- or dropping the per-build value from the
    // workflow -- would report a cached PASS from the very edit the check exists to catch. That is
    // not hypothetical here: the defect this guard was written for survived months of green builds
    // precisely because nothing looked at whether the layer had actually run.
    inputs.files(
        fileTree(rootProject.projectDir) {
            include("Dockerfile*")
            include("**/Dockerfile*")
            exclude("**/build/**")
            exclude("**/node_modules/**")
        },
        // DrainScriptIsInTheImageTest reads it: an ignored script breaks every service image.
        rootProject.file(".dockerignore"),
        rootProject.file(".github/workflows/docker.yml"),
        // ApkUpgradeIsNotCachedTest reads both: the base of the check tools is built there and not in docker.yml.
        rootProject.file(".github/workflows/tools.yml"),
        rootProject.file("deploy/tools/tools.sh")
    ).withPropertyName("imageBuilds").withPathSensitivity(PathSensitivity.RELATIVE)
}
