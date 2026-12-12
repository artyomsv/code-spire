package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round-aware re-review, slice 3: a same-head Re-run with nothing open posts its verdict with no model call. */
class NoChangeReviewTest extends ReviewWorkerInputLimitFixture {

    private static final String HEAD = "abc1234567890abc1234567890abc1234567890a";

    private static GenerateReview at(String commit, PriorRun prior) {
        return new GenerateReview(REVIEW_ID, REPO, 9, commit, null, 1, null, null, null, prior);
    }

    private static PriorRun completeAt(String head, PriorFinding... open) {
        return new PriorRun(head, "sum-1", List.of(open)).withComplete(true);
    }

    @Test
    void anUnchangedHeadWithNothingOpenMakesNoCall() {
        ReviewResult result = NoChangeReview.of(at(HEAD, completeAt(HEAD))).orElseThrow();

        assertEquals(List.of(), result.findings());
        assertEquals(ReviewResult.NO_CALL_SUMMARY, result.summary());
        assertNull(result.usage());
    }

    @Test
    void aShortShaOfTheSameHeadMakesNoCall() {
        assertTrue(NoChangeReview.of(at(HEAD.substring(0, 12), completeAt(HEAD))).isPresent());
    }

    @Test
    void anOpenFindingCalls() {
        assertTrue(NoChangeReview.of(at(HEAD, completeAt(HEAD,
                new PriorFinding("src/A.java", 4, Severity.MINOR, "TEST", "t-1")))).isEmpty());
    }

    @Test
    void aNewHeadCalls() {
        assertTrue(NoChangeReview.of(at(HEAD, completeAt("f".repeat(40)))).isEmpty());
    }

    @Test
    void anIncompletePriorRunCalls() {
        assertTrue(NoChangeReview.of(at(HEAD, new PriorRun(HEAD, "sum-1", List.of()))).isEmpty());
    }

    @Test
    void noPriorRunCalls() {
        assertTrue(NoChangeReview.of(at(HEAD, null)).isEmpty());
        assertTrue(NoChangeReview.of(at(HEAD, completeAt(null))).isEmpty());
    }

    /** End to end: the worker emits the empty result and the model is never called. */
    @Test
    void aNoChangeReRunEmitsWithoutAModelCall() {
        worker.generateReview(at(COMMIT, completeAt(COMMIT)));

        assertTrue(llmCalls.isEmpty(), "no model call");
        ReviewGenerated generated = lastReviewGenerated();
        assertEquals(ReviewResult.NO_CALL_SUMMARY, generated.result().summary());
        assertFalse(generated.result().degraded());
    }

    /** Slice 4: Re-run as full review is round 1 again, so it always calls the model, even on the same head. */
    @Test
    void aFullRerunAlwaysCallsTheModel() {
        GenerateReview full = at(HEAD, completeAt(HEAD))
                .withReviewRound(new dev.codespire.contract.review.ReviewRound(1, 3, 8));

        assertTrue(NoChangeReview.of(full).isEmpty());
    }

    /** The control: a later round on the same head with nothing open still makes no call. */
    @Test
    void aDeltaRerunOnTheSameHeadMakesNoCall() {
        GenerateReview delta = at(HEAD, completeAt(HEAD))
                .withReviewRound(new dev.codespire.contract.review.ReviewRound(2, 3, 8));

        assertTrue(NoChangeReview.of(delta).isPresent());
    }
}
