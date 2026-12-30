package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.StepSummary;
import dev.codespire.orchestrator.work.WorkReviewFixPrompt.Target;
import dev.codespire.orchestrator.work.WorkReviewFixReport.Told;
import dev.codespire.orchestrator.work.WorkReviewFixRows.Stored;
import java.util.List;
import org.junit.jupiter.api.Test;
import static dev.codespire.orchestrator.work.CheckCause.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkReviewFixReportTest {
    private static Target check(int number, CheckCause cause) {
        return new Target(number, "check:" + number, "BLOCKER", "TEST-check", "TEST-timeout", null, true, cause);
    }

    private static Stored checks(Target... targets) {
        return new Stored("old", List.of(targets), "checks", null);
    }

    private static final Target TEST = check(1, CODE);
    private static final Target DOWNLOAD = check(2, DEPENDENCY_TRANSFER);
    private static final Stored MIXED = checks(TEST, DOWNLOAD);
    private static final String LEFT = "LEFT T2: TEST-timeout";

    private static Told ready(String... deviations) {
        return new Told(new StepSummary(List.of(), List.of(), List.of(deviations)), true, true, "new");
    }

    @Test void onlyConfirmedExternalTargetsMayRemainAfterACodeChange() {
        var report = WorkReviewFixReport.of(checks(TEST, DOWNLOAD, check(3, RUNNER_LOST)), "old", ready(LEFT, "LEFT T3"));
        assertNull(report.reason());
        assertEquals(List.of(2, 3), report.left().stream().map(WorkReviewFixPrompt.Left::number).toList());
        assertEquals("review_fix_checks_left", WorkReviewFixReport.of(MIXED, "old", ready(LEFT, "LEFT T1: outage")).reason());
        assertNull(WorkReviewFixReport.of(MIXED, "old", ready()).reason());
        assertEquals("review_fix_checks_unreported", WorkReviewFixReport.of(MIXED, "old", new Told(null, true, true, "new")).reason());
    }

    @Test void incompleteOrAmbiguousDeviationsBlockEvenAfterAValidExternalEntry() {
        var incomplete = new StepSummary(List.of(), List.of(), List.of(LEFT), true);
        var report = WorkReviewFixReport.of(MIXED, "old", new Told(incomplete, true, true, "new"));
        assertEquals("review_fix_checks_unreported", report.reason());
        assertEquals(2, report.left().getFirst().number());
        for (String extra : List.of(LEFT, "LEFT T0", "LEFT T3", "LEFT T999999999999", "LEFT T1, T2",
                "left t1", "LEFT_T1", "LEFT: T1", "LEFT T1x", "note: LEFT T1", "LEFT T01", "LEFT T1 and T2",
                "x".repeat(StepSummary.MAX_ITEM_CHARS - 1) + "…"))
            assertEquals("review_fix_checks_unreported", WorkReviewFixReport.of(MIXED, "old", ready(LEFT, extra)).reason(), extra);
        for (String combined : List.of("LEFT T2: also T1", "LEFT T2: timeout\nLEFT T1", "LEFT T2 and T1: failed"))
            assertNotNull(WorkReviewFixReport.of(MIXED, "old", ready(combined)).reason(), combined);
    }

    @Test void noExceptionForLegacyUnknownAmbiguousOrConflictTargets() {
        for (Stored batch : List.of(checks(TEST, check(2, null)), checks(TEST, check(2, UNKNOWN)),
                checks(check(1, TIME_LIMIT), DOWNLOAD), checks(check(1, UNKNOWN), DOWNLOAD),
                checks(TEST, check(1, RUNNER_LOST)), checks(TEST, check(3, TIME_LIMIT)),
                new Stored("old", MIXED.targets(), "checks", new WorkReviewFixRows.Base("main", "tip", true)),
                new Stored("old", MIXED.targets(), "checks", new WorkReviewFixRows.Base("main", "tip", false)),
                new Stored("old", MIXED.targets(), "conflict", null)))
            assertNotNull(WorkReviewFixReport.of(batch, "old", ready(LEFT)).reason());
    }

    @Test void onlyASuccessfulChangedCheckpointMayProceed() {
        StepSummary summary = ready(LEFT).summary();
        for (Told told : List.of(new Told(summary, false, true, "new"), new Told(summary, true, false, "new"),
                new Told(summary, true, true, null), new Told(summary, true, true, "old")))
            assertEquals("review_fix_checks_left", WorkReviewFixReport.of(MIXED, "old", told).reason());
    }
}
