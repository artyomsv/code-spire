package dev.codespire.orchestrator.work;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MergedBasePromptTest {

    @Test
    void aCleanMergeChecksForCollisionsWithoutAddingAConflict() {
        String prompt = statusRepair(new WorkReviewFixRows.Base("main", "TEST-base", false));

        assertFalse(prompt.contains("[blocking conflict]"), prompt);
        assertMigrationInstructions(prompt);
    }

    @Test
    void aConflictStillRequiresTheMigrationCheckAfterResolution() {
        String prompt = statusRepair(new WorkReviewFixRows.Base("main", "TEST-base", true));

        assertTrue(prompt.contains("T2 [blocking conflict]"), prompt);
        assertTrue(prompt.contains("Resolve every listed file"), prompt);
        assertMigrationInstructions(prompt);
    }

    private static String statusRepair(WorkReviewFixRows.Base base) {
        WorkReviewFixPrompt.Target status = WorkReviewFixPrompt.status(1, "The next free number is V43.");
        List<WorkReviewFixPrompt.Target> targets = base.conflict()
                ? List.of(status, WorkReviewFixPrompt.conflict(2, base.branch())) : List.of(status);
        return WorkReviewFixPrompt.repairs(new WorkReviewFixRows.Stored("TEST-head", targets, "checks", base))
                .replaceAll("\\s+", " ");
    }

    private static void assertMigrationInstructions(String prompt) {
        int fence = prompt.indexOf(UntrustedText.DATA_HEADING + " Commit status description");
        assertTrue(fence > 0 && prompt.indexOf("The next free number is V43.") > fence, prompt);
        String instructions = prompt.substring(0, fence);
        assertTrue(instructions.contains("Compare the observed head `TEST-head` with the pinned base `TEST-base`"), prompt);
        assertTrue(instructions.contains("pinned base takes precedence over any number suggested by a status"), prompt);
        assertTrue(instructions.contains("For each service, inspect db/migration and all nested folders"), prompt);
        assertTrue(instructions.contains("above that service's highest version on the pinned base"), prompt);
        assertTrue(instructions.contains("branch additions in numeric order. Renumber only those that must move"), prompt);
        assertTrue(instructions.contains("filename and version references in code, tests and documentation"), prompt);
        assertTrue(instructions.contains("Leave base migrations and unrelated services unchanged"), prompt);
        assertTrue(instructions.contains("keep every protected file exactly as it is now"), prompt);
        assertTrue(instructions.contains("node tools/migrations/order.mjs check --base TEST-base --head HEAD"), prompt);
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
