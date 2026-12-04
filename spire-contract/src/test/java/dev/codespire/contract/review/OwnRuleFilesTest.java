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
        String text = Files.readString(FOLDER.resolve("secrets-and-env-handling.md"), StandardCharsets.UTF_8);
        assertTrue(RuleFileHeader.parse(text).blocking());
    }

    private static List<Path> ruleFiles() throws IOException {
        try (Stream<Path> listing = Files.list(FOLDER)) {
            return listing.filter(path -> path.getFileName().toString().endsWith(".md")).sorted().toList();
        }
    }
}
