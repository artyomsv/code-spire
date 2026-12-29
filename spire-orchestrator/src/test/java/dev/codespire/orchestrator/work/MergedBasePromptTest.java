package dev.codespire.orchestrator.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MergedBasePromptTest {

    /** Such a merge has no conflict and every test passes, and the next release does not start (artyomsv/code-spire#732). */
    @Test
    void aNewMigrationGoesAboveTheHighestOfTheBase() {
        String prompt = MergedBasePrompt.of("TEST-head", "TEST-base").replaceAll("\\s+", " ");

        assertTrue(prompt.contains("must have a number above the highest one the base has for the same service"), prompt);
        assertTrue(prompt.contains("never rename one of the base"), prompt);
    }

    @Test
    void aFixStoredByAnOlderVersionNamesTheHeadItStartsFrom() {
        WorkLandFixes.Payload stored = new WorkLandFixes.Payload("main", "TEST-base", "TEST older words: git show 'TEST-old:<file>'");

        String conflict = WorkLandFixes.instruction(stored, "land_conflict", "TEST-new");

        assertTrue(conflict.startsWith("The pull request conflicts with its base branch main.\n"), conflict);
        assertTrue(conflict.contains("git show 'TEST-new:<file>'") && conflict.contains("git show 'TEST-base:<file>'"), conflict);
        assertFalse(conflict.contains("TEST-old"), conflict);
        assertTrue(WorkLandFixes.instruction(stored, "land_branch_behind", "TEST-new").startsWith("The pull request is behind its base"));
    }

    @Test
    void aFixOfAFailedCheckKeepsItsStoredWords() {
        assertEquals("TEST check", WorkLandFixes.instruction(new WorkLandFixes.Payload("main", null, "TEST check"), "land_checks_failed", "TEST-new"));
    }
}
