package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewRunBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.PRIOR_HEAD;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REPO;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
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

    @Test
    void aFailedCompareHasNoDeltaAndThePrepareStillAnswers() {
        fx.compareFailure = new IllegalStateException("TEST compare failed");
        assertNull(deltaFrom(after(prior().withComplete(true))));
    }
}
