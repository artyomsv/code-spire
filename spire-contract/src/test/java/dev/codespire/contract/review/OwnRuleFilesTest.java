package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * This repository's own {@code .codespire.d/} files (review quality increment 4b). A header that cannot be read would
 * load the file for every change and drop its {@code blocking}, with only a summary note to say so; this test says it
 * first.
 */
class OwnRuleFilesTest {

    private static final Path FOLDER = Path.of("..", ".codespire.d");

    /** Read as the worker reads them (RepoRuleFiles): the declared kind first, so an agent file is never a rule. */
    @Test
    void everyHeaderReads() throws IOException {
        List<Path> files = ruleFiles();
        assertFalse(files.isEmpty(), "the folder was found: " + FOLDER.toAbsolutePath());
        Set<String> agentNames = new HashSet<>();
        for (Path file : files) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            String kind = RuleFileHeader.declaredKind(text);
            if ("agent".equals(kind)) {
                RepoAgent agent = RepoAgent.parse(file.getFileName().toString(), text);
                assertNull(agent.malformed(), file + ": " + agent.malformed());
                // The worker skips every agent that shares a name, so a duplicate silently runs neither.
                assertTrue(agentNames.add(agent.name()), file + " repeats the agent name " + agent.name());
                continue;
            }
            assertNull(kind, file + " declares a kind the worker does not read");
            RuleFileHeader header = RuleFileHeader.parse(text);
            assertNull(header.malformed(), file + ": " + header.malformed());
            assertFalse(header.paths().isEmpty(), file + " is scoped to the paths it governs");
        }
        assertTrue(agentNames.containsAll(Set.of("architecture-sheets", "docs-accuracy")),
                "both repository agents must be present: " + agentNames);
    }

    /** The architecture agent costs a call only when a structural file changes, never on a prose-only change. */
    @Test
    void theArchitectureAgentRunsOnStructuralChangesOnly() throws IOException {
        RepoAgent agent = agent("architecture-sheets.md");
        assertTrue(agent.matchesAny(List.of("spire-orchestrator/src/main/resources/db/migration/V200__test.sql")));
        assertTrue(agent.matchesAny(List.of("settings.gradle.kts")));
        assertTrue(agent.matchesAny(List.of("docs/architecture/sheets/13-review-flow.mjs")));
        assertTrue(agent.matchesAny(List.of("spire-gateway/src/main/java/dev/codespire/gateway/attention/A.java")));
        assertFalse(agent.matchesAny(List.of("README.md")));
        assertFalse(agent.matchesAny(List.of("docs/HISTORY.md", "spire-orchestrator/src/main/java/A.java")));
        assertFalse(agent.matchesAny(List.of("spire-runtime-k8s/src/test/docker/unit/Dockerfile")));
    }

    private static RepoAgent agent(String name) throws IOException {
        return RepoAgent.parse(name, Files.readString(FOLDER.resolve(name), StandardCharsets.UTF_8));
    }

    @Test
    void theSecretsRulesBlock() throws IOException {
        assertTrue(header("secrets-and-env-handling.md").blocking());
    }

    /** Every kind of file the secrets rules govern loads them: backend, frontend, SQL, configuration, deployment. */
    @Test
    void theSecretsRulesReachEveryFileKindTheyGovern() throws IOException {
        RuleFileHeader secrets = header("secrets-and-env-handling.md");
        for (String path : List.of("spire-ui/src/api.ts", "spire-ui/src/App.tsx", "tools/review-eval/lib.mjs",
                "spire-orchestrator/src/main/resources/db/migration/V1__init.sql",
                "spire-gateway/src/main/resources/application.yml", "deploy/.env.example", "deploy/helm/spire/values.yaml",
                "spire-review-worker/src/main/java/A.java")) {
            assertTrue(secrets.matchesAny(List.of(path)), path);
        }
    }

    private static RuleFileHeader header(String name) throws IOException {
        return RuleFileHeader.parse(Files.readString(FOLDER.resolve(name), StandardCharsets.UTF_8));
    }

    private static List<Path> ruleFiles() throws IOException {
        try (Stream<Path> listing = Files.list(FOLDER)) {
            return listing.filter(path -> path.getFileName().toString().endsWith(".md")).sorted().toList();
        }
    }
}
