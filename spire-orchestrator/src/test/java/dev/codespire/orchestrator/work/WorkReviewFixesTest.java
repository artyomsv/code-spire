package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.StepSummary;
import dev.codespire.orchestrator.readmodel.ReviewDetail;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** What a review fix run is told, and how the findings it leaves are read back (artyomsv/code-spire#623). */
class WorkReviewFixesTest {

    private static final List<ReviewDetail.FindingView> BLOCKING = List.of(
            new ReviewDetail.FindingView("warning", "src/TEST/A.java:12", "TEST-message-one", "TEST-thread-1"),
            new ReviewDetail.FindingView("critical", "src/TEST/B.java", "TEST-message-two", null));

    private static final ReviewDetail.FindingView MINOR = new ReviewDetail.FindingView("minor", "src/TEST/C.java:3", "TEST-message-three", "TEST-thread-3");
    private static final ReviewDetail.FindingView NIT = new ReviewDetail.FindingView("nit", "src/TEST/D.java:4", "TEST-message-four", null);

    @Test
    void numbersEachTargetOnceInTheOrderTheReviewCountedThem() {
        List<WorkReviewFixes.Target> targets = WorkReviewFixes.targetsOf(BLOCKING, BLOCKING);

        assertEquals(List.of(new WorkReviewFixes.Target(1, "warning", "src/TEST/A.java:12", "TEST-message-one", "TEST-thread-1", true),
                new WorkReviewFixes.Target(2, "critical", "src/TEST/B.java", "TEST-message-two", null, true)), targets);
    }

    /** The loop saves people work: every open finding is a target, the blocking ones first, each once. */
    @Test
    void fixesEveryOpenFindingWithTheBlockingOnesFirst() {
        List<ReviewDetail.FindingView> open = List.of(MINOR, BLOCKING.get(1), NIT, BLOCKING.get(0));

        List<WorkReviewFixes.Target> targets = WorkReviewFixes.targetsOf(BLOCKING, open);

        assertEquals(List.of("TEST-message-one", "TEST-message-two", "TEST-message-three", "TEST-message-four"),
                targets.stream().map(WorkReviewFixes.Target::message).toList());
        assertEquals(List.of(true, true, false, false), targets.stream().map(WorkReviewFixes.Target::blocking).toList());
        assertEquals(List.of(1, 2, 3, 4), targets.stream().map(WorkReviewFixes.Target::number).toList());
    }

    @Test
    void onlyALeftBlockingFindingHandsTheItemOver() {
        List<WorkReviewFixes.Target> targets = WorkReviewFixes.targetsOf(BLOCKING, List.of(MINOR, NIT));

        assertFalse(WorkReviewFixes.leavesABlocker(List.of(new WorkReviewFixes.Left(3, "TEST"), new WorkReviewFixes.Left(4, "TEST")), targets));
        assertTrue(WorkReviewFixes.leavesABlocker(List.of(new WorkReviewFixes.Left(4, "TEST"), new WorkReviewFixes.Left(2, "TEST")), targets));
    }

    @Test
    void thePromptFencesTheFindingsAsDataAndSaysHowToLeaveOne() {
        String prompt = WorkReviewFixes.prompt("c".repeat(40), WorkReviewFixes.targetsOf(BLOCKING, List.of(MINOR)));

        assertTrue(prompt.contains("c".repeat(40)), "the head the review held");
        assertTrue(prompt.contains(UntrustedText.DATA_HEADING + " " + WorkReviewFixes.TARGETS_LABEL), prompt);
        assertTrue(prompt.contains("T1 [warning, blocks approval] src/TEST/A.java:12\nTEST-message-one"), prompt);
        assertTrue(prompt.contains("T2 [critical, blocks approval] src/TEST/B.java\nTEST-message-two"), prompt);
        assertTrue(prompt.contains("T3 [minor] src/TEST/C.java:3\nTEST-message-three"), prompt);
        assertTrue(prompt.contains("Fix every finding"), prompt);
        assertTrue(prompt.contains("LEFT T2:"), "the form a left finding takes");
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

        assertEquals(List.of(new WorkReviewFixes.Left(2, "TEST-reason the check already exists"), new WorkReviewFixes.Left(1, "TEST-reason-one")),
                WorkReviewFixes.leftOf(summary, 2));
    }

    @Test
    void ignoresNumbersOutsideTheBatch() {
        StepSummary summary = new StepSummary(List.of(), List.of(), List.of("LEFT T0: TEST", "LEFT T3: TEST", "LEFT T99999999999: TEST"));

        assertEquals(List.of(), WorkReviewFixes.leftOf(summary, 2));
    }

    @Test
    void noSummaryLeavesNothing() {
        assertEquals(List.of(), WorkReviewFixes.leftOf(null, 2));
        assertEquals(List.of(), WorkReviewFixes.leftOf(new StepSummary(List.of("LEFT T1: a decision, not a deviation"), List.of(), List.of()), 2));
    }
}
