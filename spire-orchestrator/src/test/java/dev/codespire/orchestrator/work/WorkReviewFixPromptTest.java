package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.StepSummary;
import dev.codespire.orchestrator.readmodel.ReviewFixFindings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** What a review fix run is told, and how the findings it leaves are read back (artyomsv/code-spire#623). */
class WorkReviewFixPromptTest {

    private static final ReviewFixFindings.Open MINOR =
            new ReviewFixFindings.Open("t:TEST-thread-3", "minor", "src/TEST/C.java:3", "TEST-message-three", "TEST-thread-3", false);
    private static final ReviewFixFindings.Open BLOCKER_B =
            new ReviewFixFindings.Open("l:src/TEST/B.java", "critical", "src/TEST/B.java", "TEST-message-two", null, true);
    private static final ReviewFixFindings.Open NIT =
            new ReviewFixFindings.Open("l:src/TEST/D.java:4", "nit", "src/TEST/D.java:4", "TEST-message-four", null, false);
    private static final ReviewFixFindings.Open BLOCKER_A =
            new ReviewFixFindings.Open("t:TEST-thread-1", "warning", "src/TEST/A.java:12", "TEST-message-one", "TEST-thread-1", true);

    private static ReviewFixFindings.Snapshot snapshot(ReviewFixFindings.Open... open) {
        return new ReviewFixFindings.Snapshot(List.of(open));
    }

    /** The loop saves people work: every open finding is a target, the blocking ones first, in the order counted. */
    @Test
    void fixesEveryOpenFindingWithTheBlockingOnesFirst() {
        List<WorkReviewFixPrompt.Target> targets = WorkReviewFixPrompt.targetsOf(snapshot(MINOR, BLOCKER_B, NIT, BLOCKER_A));

        assertEquals(List.of("TEST-message-two", "TEST-message-one", "TEST-message-three", "TEST-message-four"),
                targets.stream().map(WorkReviewFixPrompt.Target::message).toList());
        assertEquals(List.of(true, true, false, false), targets.stream().map(WorkReviewFixPrompt.Target::blocking).toList());
        assertEquals(List.of(1, 2, 3, 4), targets.stream().map(WorkReviewFixPrompt.Target::number).toList());
        assertEquals(new WorkReviewFixPrompt.Target(2, "t:TEST-thread-1", "warning", "src/TEST/A.java:12", "TEST-message-one",
                "TEST-thread-1", true), targets.get(1));
    }

    /**
     * Two findings filed from one discussion share its thread but are counted apart by their anchors: both are fixed.
     * Keyed by thread they would collapse into one target and the second would never be fixed or counted.
     */
    @Test
    void findingsThatShareAThreadAreTwoTargetsWhenTheReviewCountsThemApart() {
        ReviewFixFindings.Open first = new ReviewFixFindings.Open("l:src/TEST/E.java:1", "major", "src/TEST/E.java:1", "TEST-one", "TEST-thread-9", true);
        ReviewFixFindings.Open second = new ReviewFixFindings.Open("l:src/TEST/E.java:9", "major", "src/TEST/E.java:9", "TEST-two", "TEST-thread-9", true);

        assertEquals(2, WorkReviewFixPrompt.targetsOf(snapshot(first, second)).size());
    }

    @Test
    void onlyALeftBlockingFindingHandsTheItemOver() {
        List<WorkReviewFixPrompt.Target> targets = WorkReviewFixPrompt.targetsOf(snapshot(BLOCKER_A, BLOCKER_B, MINOR, NIT));
        StepSummary summary = new StepSummary(List.of(), List.of(), List.of("LEFT T3: TEST"));

        assertFalse(WorkReviewFixPrompt.leavesABlocker(List.of(new WorkReviewFixPrompt.Left(3, "TEST"), new WorkReviewFixPrompt.Left(4, "TEST")),
                targets, summary));
        assertTrue(WorkReviewFixPrompt.leavesABlocker(List.of(new WorkReviewFixPrompt.Left(4, "TEST"), new WorkReviewFixPrompt.Left(2, "TEST")),
                targets, summary));
        assertFalse(WorkReviewFixPrompt.leavesABlocker(List.of(), targets, summary));
    }

    /** A summary holds at most {@link StepSummary#MAX_ITEMS} deviations: a full one may have lost a blocking LEFT. */
    @Test
    void aFullSummaryThatLeavesAnythingHandsTheItemOver() {
        List<WorkReviewFixPrompt.Target> targets = WorkReviewFixPrompt.targetsOf(snapshot(BLOCKER_A, MINOR));
        List<String> deviations = new ArrayList<>(List.of("LEFT T2: TEST"));
        while (deviations.size() < StepSummary.MAX_ITEMS) deviations.add("TEST-deviation-" + deviations.size());
        StepSummary full = new StepSummary(List.of(), List.of(), deviations);

        assertTrue(WorkReviewFixPrompt.leavesABlocker(List.of(new WorkReviewFixPrompt.Left(2, "TEST")), targets, full));
    }

    @Test
    void thePromptFencesTheFindingsAsDataAndSaysHowToLeaveOne() {
        String prompt = WorkReviewFixPrompt.prompt("c".repeat(40), WorkReviewFixPrompt.targetsOf(snapshot(BLOCKER_A, BLOCKER_B, MINOR)));

        assertTrue(prompt.contains("c".repeat(40)), "the head the review held");
        assertTrue(prompt.contains(UntrustedText.DATA_HEADING + " " + WorkReviewFixPrompt.TARGETS_LABEL), prompt);
        assertTrue(prompt.contains("T1 [warning, blocks approval] src/TEST/A.java:12\nTEST-message-one"), prompt);
        assertTrue(prompt.contains("T2 [critical, blocks approval] src/TEST/B.java\nTEST-message-two"), prompt);
        assertTrue(prompt.contains("T3 [minor] src/TEST/C.java:3\nTEST-message-three"), prompt);
        assertTrue(prompt.contains("Fix every finding"), prompt);
        assertTrue(prompt.contains("LEFT T2:"), "the form a left finding takes");
        assertTrue(prompt.contains("Put every LEFT item before any other deviation"), prompt);
        assertTrue(prompt.contains("SPIRE_STEP_SUMMARY"), "where the summary goes");
        // The findings come after every instruction, inside the fence, so nothing a reviewer wrote reads as one.
        assertTrue(prompt.indexOf("TEST-message-one") > prompt.indexOf("SPIRE_STEP_SUMMARY"));
    }

    @Test
    void readsEachLeftTargetOnceWithItsReason() {
        StepSummary summary = new StepSummary(List.of(), List.of(), List.of(
                "LEFT T2: TEST-reason the check already exists",
                "  left t1 : not this form",
                "LEFT T1:TEST-reason-one",
                "LEFT T1: TEST-second reason for the same target",
                "renamed a helper, LEFT T2: not at the start"));

        assertEquals(List.of(new WorkReviewFixPrompt.Left(2, "TEST-reason the check already exists"), new WorkReviewFixPrompt.Left(1, "TEST-reason-one")),
                WorkReviewFixPrompt.leftOf(summary, 2));
    }

    @Test
    void ignoresNumbersOutsideTheBatch() {
        StepSummary summary = new StepSummary(List.of(), List.of(), List.of("LEFT T0: TEST", "LEFT T3: TEST", "LEFT T99999999999: TEST"));

        assertEquals(List.of(), WorkReviewFixPrompt.leftOf(summary, 2));
    }

    @Test
    void noSummaryLeavesNothing() {
        assertEquals(List.of(), WorkReviewFixPrompt.leftOf(null, 2));
        assertEquals(List.of(), WorkReviewFixPrompt.leftOf(new StepSummary(List.of("LEFT T1: a decision, not a deviation"), List.of(), List.of()), 2));
    }

    @Test void aLeftThatNamesNoCheckOfTheBatchIsUnclear() {
        for (String unclear : List.of("LEFT T1, T2: TEST", "LEFT T3: TEST", "LEFT: T1", "- LEFT the first check", "left t1: TEST",
                "comment LEFT T1", "LEFT T1: also T2", "LEFT unknown"))
            assertTrue(WorkReviewFixPrompt.leftUnclear(new StepSummary(List.of(), List.of(), List.of(unclear)), 2), unclear);
        for (String clear : List.of("LEFT T1", "LEFT T2: TEST", "Left over code was removed", "renamed a helper",
                "Used a LEFT JOIN", "LEFT T1: no retries left", "LEFT T2: LEFT JOIN failed"))
            assertFalse(WorkReviewFixPrompt.leftUnclear(new StepSummary(List.of(), List.of(), List.of(clear)), 2), clear);
    }

    @Test void checksAcceptBareTargetNumbersButFindingsStillRequireReasons() {
        StepSummary summary = new StepSummary(List.of(), List.of(), List.of(
                "LEFT T0", "LEFT T3", "LEFT T2x", "LEFT T9999999999999", "LEFT T1", "LEFT T1: duplicate", "LEFT T2:"));
        assertEquals(List.of(new WorkReviewFixPrompt.Left(1, ""), new WorkReviewFixPrompt.Left(2, "")),
                WorkReviewFixPrompt.checksLeft(summary, 2));
        assertEquals(List.of(new WorkReviewFixPrompt.Left(1, "duplicate")), WorkReviewFixPrompt.leftOf(summary, 2));
    }

    @Test void checkSectionBudgetIncludesInstructionsAndTheFenceAroundRelatedEvidence() {
        String facts = "Failed job in the same run: test ```\nWorkGateChannelsIT FAILED\n";
        int remaining = 18_000 - WorkReviewFixPrompt.checks(checkWith(facts)).length();
        var exact = checkWith(facts + "x".repeat(remaining));
        String rendered = WorkReviewFixPrompt.checks(exact);
        assertEquals(18_000, rendered.length());
        assertTrue(rendered.contains("\n````\nsummary\n" + facts));
        assertTrue(rendered.endsWith("\n````\n"));
        assertTrue(WorkReviewCheckRead.fits(exact));
        assertFalse(WorkReviewCheckRead.fits(checkWith(facts + "x".repeat(remaining + 1))));
    }

    private static List<WorkReviewFixPrompt.Target> checkWith(String facts) {
        return List.of(new WorkReviewFixPrompt.Target(1, "check:1", "BLOCKER", "summary", facts, null, true));
    }
}
