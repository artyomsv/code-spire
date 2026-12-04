package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

    @Test
    void everyHeaderReads() throws IOException {
        List<Path> files = ruleFiles();
        assertFalse(files.isEmpty(), "the folder was found: " + FOLDER.toAbsolutePath());
        for (Path file : files) {
            RuleFileHeader header = RuleFileHeader.parse(Files.readString(file, StandardCharsets.UTF_8));
            assertNull(header.malformed(), file + ": " + header.malformed());
            assertFalse(header.paths().isEmpty(), file + " is scoped to the paths it governs");
        }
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
