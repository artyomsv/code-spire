package dev.codespire.orchestrator.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MergedBasePromptTest {

    /** Such a merge has no conflict and every test passes, and the next release does not start (artyomsv/code-spire#732). */
    @Test
    void aNewMigrationGoesAboveTheHighestOfTheBase() {
        String prompt = MergedBasePrompt.of("TEST-head", "TEST-base").replaceAll("\\s+", " ");

        assertTrue(prompt.contains("must have a number above the highest one the base has in the same folder"), prompt);
        assertTrue(prompt.contains("never rename one of the base"), prompt);
    }
}
