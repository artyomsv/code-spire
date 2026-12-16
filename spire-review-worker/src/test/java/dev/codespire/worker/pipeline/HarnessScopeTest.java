package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.ReviewRunBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.PRIOR_HEAD;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REPO;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.answer;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.finish;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prepareReview;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prior;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.priorA;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The harness path's re-review scope bound (review quality increment 3): the prepare remembers the prior head, the
 * finish bounds the parsed answer to lines changed since it. The fixture's compare changes src/A.java line 3 only.
 */
class HarnessScopeTest {

    private HarnessReviewWorkerFixture fx;

    @BeforeEach
    void setUp() {
        fx = new HarnessReviewWorkerFixture();
    }

    private static String minor(String path, int line) {
        return "{\"path\":\"" + path + "\",\"line\":" + line + ",\"endLine\":" + line
                + ",\"severity\":\"MINOR\",\"message\":\"TEST-MINOR\",\"scenario\":\"TEST scenario\",\"suggestion\":null}";
    }

    private String remembered() {
        return fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(HarnessScope.scopeKey(ROUND));
    }

    private static PrepareHarnessReview reviewAfterAnEarlierOne() {
        return new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, null, null, prior(), ROUND,
                ReviewRunBinding.Kind.REVIEW);
    }

    @Test
    void aReviewAfterAnEarlierOneRemembersThePriorHead() {
        fx.worker.prepare(reviewAfterAnEarlierOne());
        assertEquals(PRIOR_HEAD, remembered());
    }

    @Test
    void aFirstReviewRemembersNothing() {
        fx.worker.prepare(prepareReview(null));
        assertNull(remembered());
    }

    @Test
    void aRememberedHeadBoundsTheFinishedReview() {
        fx.worker.prepare(reviewAfterAnEarlierOne());

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(minor("src/A.java", 3) + ","
                + minor("src/B.java", 9), "")));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(List.of("src/A.java"), result.findings().stream().map(f -> f.path()).toList());
        assertTrue(result.summary().contains("1 new finding below Major was not posted"), result.summary());
    }

    /**
     * A force push: the forge says the prior head is not an ancestor, so the bound compares the pull request as it was
     * reviewed (from the stored target head) with the pull request now (force-push design §3).
     */
    @Test
    void aForcePushIsBoundedThroughThePullRequestThenAndNow() {
        fx.ancestry = java.util.Optional.of(false);
        fx.idempotency.markPosted(REVIEW_ID, PRIOR_HEAD, ReviewBase.KEY, "c".repeat(40));
        fx.compareDiff = HarnessReviewWorkerFixture.TOUCHES_A3.replace("+new3", "+NEW3");
        fx.worker.prepare(reviewAfterAnEarlierOne());

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(minor("src/A.java", 3) + ","
                + minor("src/B.java", 9), "")));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(List.of("src/A.java"), result.findings().stream().map(f -> f.path()).toList());
        assertTrue(result.summary().contains("(compared through a force push)"), result.summary());
    }

    /** Nothing stored for the prior head: a force push is not bounded, as before. */
    @Test
    void aForcePushWithNoStoredTargetHeadIsNotBounded() {
        fx.ancestry = java.util.Optional.of(false);
        fx.worker.prepare(reviewAfterAnEarlierOne());

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(minor("src/B.java", 9), "")));

        assertEquals(1, fx.last(HarnessReviewGenerated.class).result().findings().size());
    }

    /** A line the compare changed that the pull request's own diff does not is not part of the delta (spec §2). */
    @Test
    void aCompareLineOutsideThePullRequestIsNotDelta() {
        fx.pullRequestDiff = HarnessReviewWorkerFixture.RENAME_DIFF;
        fx.worker.prepare(reviewAfterAnEarlierOne());

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(minor("src/A.java", 3), "")));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(0, result.findings().size());
        assertTrue(DroppedFindingsNote.summaryAndList(result).contains("`src/A.java:3` (Minor)"));
    }

    /** The pull request's diff cannot be read: the delta is the compare alone (fail open). */
    @Test
    void anUnreadablePullRequestDiffKeepsTheCompare() {
        fx.pullRequestDiffFailure = new IllegalStateException("TEST forge down");
        fx.worker.prepare(reviewAfterAnEarlierOne());

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(minor("src/A.java", 3), "")));

        assertEquals(1, fx.last(HarnessReviewGenerated.class).result().findings().size());
    }

    /** From the round threshold a new Major off the changed lines is listed, not posted (round-aware re-review). */
    @Test
    void aLateRoundListsAMajorOffTheChangedLines() {
        fx.worker.prepare(reviewAfterAnEarlierOne());
        String major = minor("src/B.java", 9).replace("\"MINOR\"", "\"MAJOR\"");

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(major, ""))
                .withReviewRound(new ReviewRound(4, 3, ReviewRound.NO_LIMIT)));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(0, result.findings().size());
        assertTrue(DroppedFindingsNote.summaryAndList(result).contains("`src/B.java:9` (Major)"));
    }

    /**
     * The round limit applies even when no head was remembered (plan review I5): with no delta known, a new Major is
     * posted and a Minor is counted (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md).
     */
    @Test
    void theRoundLimitAppliesWithNoRememberedHead() {
        String major = minor("src/B.java", 9).replace("\"MINOR\"", "\"MAJOR\"");

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(major + "," + minor("src/A.java", 3), ""))
                .withReviewRound(new ReviewRound(8, 3, 8)));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(1, result.findings().size());
        assertEquals("src/B.java", result.findings().getFirst().path());
        assertEquals(0, result.limitHeld());
        assertTrue(result.summary().contains("1 new finding was not posted: from the round limit (round 8)"),
                result.summary());
    }

    @Test
    void aRoundWithNoRememberedHeadIsNotBounded() {
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(minor("src/A.java", 3) + ","
                + minor("src/B.java", 9), "")));

        assertEquals(2, fx.last(HarnessReviewGenerated.class).result().findings().size());
    }

    @Test
    void aReReviewIsBoundedToo() throws Exception {
        fx.seedPreparedPrior(true, priorA());
        fx.idempotency.claim(REVIEW_ID, COMMIT, HarnessScope.scopeKey(ROUND));
        fx.idempotency.markPosted(REVIEW_ID, COMMIT, HarnessScope.scopeKey(ROUND), PRIOR_HEAD);

        fx.worker.finish(finish(ReviewRunBinding.Kind.RECONCILE, answer(minor("src/B.java", 9),
                HarnessReviewWorkerFixture.verdict(1, "still-open"))));

        assertEquals(0, fx.last(HarnessReviewGenerated.class).result().findings().size());
    }
}
