pluginManagement {
    val quarkusPluginVersion: String by settings
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("io.quarkus") version quarkusPluginVersion
    }
}

rootProject.name = "code-spire"

include("spire-contract")
include("spire-arch")
include("spire-encryption")
include("spire-diff")
include("spire-scm-bitbucket")
include("spire-scm-github")
include("spire-scm-gitlab")
include("spire-http")
include("spire-object-store")
include("spire-context-jira")
include("spire-context-confluence")
include("spire-context-github")
include("spire-context-gitlab")
include("spire-context-code")
include("spire-llm")
include("spire-llm-catalog")
include("spire-check-tools")
include("spire-image-store")
include("spire-harness")
include("spire-harness-codex")
include("spire-harness-claude-code")
include("spire-secrets")
include("spire-workspace")
include("spire-worksource")
include("spire-worksource-github")
include("spire-worksource-jira")
include("spire-worksource-gitlab")
include("spire-runtime")
include("spire-runtime-docker")
include("spire-runtime-k8s")
include("spire-publisher")
include("spire-model-proxy")
include("spire-run-worker")
include("spire-gateway")
include("spire-review-worker")
include("spire-orchestrator")

include("spire-e2e")
include("spire-agent-image")
// The API replay of tools/review-eval (review agents 2c): run by a manual CI job, never a shipped service.
include("spire-review-eval")
