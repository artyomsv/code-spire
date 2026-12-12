package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.ReviewRunBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.PRIOR_HEAD;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REPO;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.answer;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.finish;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prepareReview;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prior;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The harness prepare names the head its agent may diff from (round-aware re-review, slice 2). The fixture's compare
 * and pull request diff both change src/A.java.
 */
class HarnessPrepareDeltaTest {

    private HarnessReviewWorkerFixture fx;

    @BeforeEach
    void setUp() {
        fx = new HarnessReviewWorkerFixture();
        fx.ancestry = Optional.of(true);
        fx.baseSeenAt(PRIOR_HEAD);
    }

    private static PrepareHarnessReview after(PriorRun prior) {
        return new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, null, null, prior, ROUND,
                ReviewRunBinding.Kind.REVIEW);
    }

    private String deltaFrom(PrepareHarnessReview command) {
        fx.worker.prepare(command);
        return fx.last(HarnessReviewPrepared.class).deltaFrom();
    }

    @Test
    void aConfirmedAncestorWithAChangedPullRequestFileIsTheDelta() {
        assertEquals(PRIOR_HEAD, deltaFrom(after(prior().withComplete(true))));
    }

    @Test
    void aRewrittenHistoryHasNoDelta() {
        fx.ancestry = Optional.of(false);
        assertNull(deltaFrom(after(prior().withComplete(true))));
    }

    @Test
    void anUnknownAncestryHasNoDelta() {
        fx.ancestry = Optional.empty();
        assertNull(deltaFrom(after(prior().withComplete(true))));
    }

    @Test
    void aCompareOutsideThePullRequestHasNoDelta() {
        fx.pullRequestDiff = "diff --git a/src/B.java b/src/B.java\n"
                + "--- a/src/B.java\n+++ b/src/B.java\n@@ -2,3 +2,3 @@\n line2\n-old3\n+new3\n line4\n";
        assertNull(deltaFrom(after(prior().withComplete(true))));
    }

    /** Review of PR #535: with no target head kept for the prior head, a moved-back base cannot be ruled out. */
    @Test
    void noKeptTargetHeadHasNoDelta() {
        fx.idempotency.slots.clear();
        assertNull(deltaFrom(after(prior().withComplete(true))));
    }

    @Test
    void aPriorReviewNotKnownCompleteHasNoDelta() {
        assertNull(deltaFrom(after(prior())));
    }

    @Test
    void aFirstReviewHasNoDelta() {
        assertNull(deltaFrom(prepareReview(null)));
    }

    /**
     * A redelivered prepare names the head the first one named: the orchestrator launches on the first, and the finish
     * must name what that launch gave the agent (the posted round line).
     */
    @Test
    void aRedeliveredPrepareKeepsTheFirstDelta() {
        deltaFrom(after(prior().withComplete(true)));
        fx.ancestry = Optional.of(false);

        assertEquals(PRIOR_HEAD, deltaFrom(after(prior().withComplete(true))));
    }

    /** A round from 2 that the prepare gave a delta names its head on the finished review (the round line, spec §7). */
    @Test
    void aDeltaRoundNamesItsHeadOnTheFinishedReview() {
        deltaFrom(after(prior().withComplete(true)));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        assertEquals(PRIOR_HEAD, fx.last(HarnessReviewGenerated.class).result().deltaFrom());
    }

    /** With no round the orchestrator wrote the whole-change prompt, so the finish names no head. */
    @Test
    void aFinishWithNoRoundNamesNoHead() {
        deltaFrom(after(prior().withComplete(true)));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")));

        assertNull(fx.last(HarnessReviewGenerated.class).result().deltaFrom());
    }

    @Test
    void aPrepareWithNoDeltaNamesNoHeadOnTheFinish() {
        fx.ancestry = Optional.of(false);
        deltaFrom(after(prior().withComplete(true)));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        assertNull(fx.last(HarnessReviewGenerated.class).result().deltaFrom());
    }

    @Test
    void aFailedCompareHasNoDeltaAndThePrepareStillAnswers() {
        fx.compareFailure = new IllegalStateException("TEST compare failed");
        assertNull(deltaFrom(after(prior().withComplete(true))));
    }
}
