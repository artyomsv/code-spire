package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether the last posted review read the whole change (round-aware re-review, slice 2, V136): only then may the next
 * round read just the change since its head.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ReviewProjectionCompletenessIT {

    private static final String HEAD = "ccc333";

    @Inject ReviewProjection projection;

    private String header(String slug) {
        String reviewId = "review::ws/" + slug + "#1";
        projection.registerHeader(reviewId, new RepoRef("ws", slug), 1L,
                "t", "a", "aid", "src", "dst", HEAD, "http://x", "github", "reviewing", 0);
        return reviewId;
    }

    private String token(String reviewId) {
        return projection.runTokenOf(reviewId).orElseThrow();
    }

    /** Posts one outcome of a whole forge diff on a fresh review, by the run that wrote it, and returns its prior run. */
    private PriorRun postedPrior(String slug, ReviewResult outcome) {
        String reviewId = header(slug);
        projection.setDiffSize(reviewId, HEAD, 100L, false);
        projection.recordOutcome(reviewId, outcome, 4);
        projection.recordPosted(reviewId, HEAD, "sum-1", token(reviewId));
        return projection.priorRunFor(reviewId).orElseThrow();
    }

    private static ReviewResult cleanOutcome() {
        return new ReviewResult(List.of(), "summary", ModelUsage.of("m", 1, 1));
    }

    @Test
    void aCompletePostedReviewIsComplete() {
        assertTrue(postedPrior("complete-it", cleanOutcome()).complete());
    }

    @Test
    void aDegradedPostedReviewIsNotComplete() {
        assertFalse(postedPrior("degraded-it", ReviewResult.degraded("partial", ModelUsage.of("m", 1, 1))).complete());
    }

    @Test
    void aReviewWithAnOmittedFileIsNotComplete() {
        assertFalse(postedPrior("omitted-it", cleanOutcome().withOmittedFiles(List.of("src/Big.java"))).complete());
    }

    @Test
    void aReviewWithACutDiffIsNotComplete() {
        assertFalse(postedPrior("cut-it", cleanOutcome().withClippedInputs(List.of(ReviewResult.DIFF_INPUT)))
                .complete());
    }

    /** Final review of slice 2: an agent that did not answer never read its part of the change. */
    @Test
    void aReviewWithAFailedAgentIsNotComplete() {
        assertFalse(postedPrior("failed-agent-it", cleanOutcome().withFailedAgents(
                List.of(new FailedAgent("security", "TEST timeout")))).complete());
    }

    /** A result clipped without naming what (written before the inputs were named) is read as the worst case. */
    @Test
    void aLegacyTruncatedReviewIsNotComplete() {
        assertFalse(postedPrior("legacy-cut-it", cleanOutcome().withTruncated(true)).complete());
    }

    /** Review of PR #535: a diff the forge itself cut (GitLab's overflow) never names the files it left out. */
    @Test
    void aReviewOfADiffTheForgeCutIsNotComplete() {
        String reviewId = header("forge-cut-it");
        projection.setDiffSize(reviewId, HEAD, 100L, true);
        projection.recordOutcome(reviewId, cleanOutcome(), 4);
        projection.recordPosted(reviewId, HEAD, "sum-1", token(reviewId));
        assertFalse(projection.priorRunFor(reviewId).orElseThrow().complete());
    }

    /** Review of PR #535: a forge diff measured for another commit says nothing of this one. */
    @Test
    void aForgeDiffOfAnotherCommitIsNotComplete() {
        String reviewId = header("forge-other-it");
        projection.setDiffSize(reviewId, "bbb222", 100L, false);
        projection.recordOutcome(reviewId, cleanOutcome(), 4);
        projection.recordPosted(reviewId, HEAD, "sum-1", token(reviewId));
        assertFalse(projection.priorRunFor(reviewId).orElseThrow().complete());
    }

    /**
     * Review of PR #535: a late post of an earlier run of the same head (a Re-run started a new run, whose complete
     * outcome is stored but not yet posted) must not take that outcome's flag.
     */
    @Test
    void aPostByAnotherRunIsNotComplete() {
        String reviewId = header("other-run-it");
        String earlier = token(reviewId);
        projection.markRerunStarted(reviewId, 1);
        projection.setDiffSize(reviewId, HEAD, 100L, false);
        projection.recordOutcome(reviewId, cleanOutcome(), 4);
        projection.recordPosted(reviewId, HEAD, "sum-1", earlier);
        assertFalse(projection.priorRunFor(reviewId).orElseThrow().complete());
    }

    /** A post from a worker that sends no run token is not known to be complete. */
    @Test
    void aPostWithNoRunTokenIsNotComplete() {
        String reviewId = header("no-token-it");
        projection.setDiffSize(reviewId, HEAD, 100L, false);
        projection.recordOutcome(reviewId, cleanOutcome(), 4);
        projection.recordPosted(reviewId, HEAD, "sum-1", null);
        assertFalse(projection.priorRunFor(reviewId).orElseThrow().complete());
    }

    @Test
    void aLaterOutcomeBeforeItsPostDoesNotChangeThePostedFlag() {
        String reviewId = header("later-it");
        projection.setDiffSize(reviewId, HEAD, 100L, false);
        projection.recordOutcome(reviewId, cleanOutcome(), 4);
        projection.recordPosted(reviewId, HEAD, "sum-1", token(reviewId));
        projection.recordOutcome(reviewId, cleanOutcome().withOmittedFiles(List.of("src/Big.java")), 4);
        assertTrue(projection.priorRunFor(reviewId).orElseThrow().complete());
    }
}
