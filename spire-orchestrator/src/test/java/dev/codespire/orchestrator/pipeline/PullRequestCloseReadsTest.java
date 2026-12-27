package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.OpenReview;
import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.Row;
import dev.codespire.orchestrator.readmodel.PullRequestEnd;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The two statements of a close that no webhook reported, on the real tables. The tests of this module share them. */
@QuarkusTest
class PullRequestCloseReadsTest {

    @Inject PullRequestCloseReads reads;
    @Inject ReviewProjection projection;

    private List<OpenReview> openWith(long pr) {
        return reads.openReviews().stream().filter(review -> review.prId() == pr).toList();
    }

    private static long completed(ReviewProjection projection) {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);
        return pr;
    }

    @Test
    void aReviewWithAnOpenPullRequestIsListed() {
        long pr = completed(projection);
        assertEquals(List.of(new OpenReview(ReviewFixtures.repositoryId(), ReviewFixtures.reviewIdFor(pr),
                ReviewFixtures.REPO_REF, pr)), openWith(pr));
    }

    @Test
    void anEndedOneAndAnArchivedOneAreNot() {
        long merged = completed(projection);
        projection.setPrState(ReviewFixtures.reviewIdFor(merged), "MERGED");
        long archived = completed(projection);
        projection.archiveReview(ReviewFixtures.WS, ReviewFixtures.REPO, archived);
        assertTrue(openWith(merged).isEmpty());
        assertTrue(openWith(archived).isEmpty());
    }

    /** Only a report of the pull request moves the mark; every other history line leaves it. */
    @Test
    void theRowSaysWhereTheLastReportIs() {
        long pr = completed(projection);
        String reviewId = ReviewFixtures.reviewIdFor(pr);
        projection.appendEvent(reviewId, "integration", PullRequestEnd.REPORT, "TEST-first");
        Row first = reads.find(reviewId).orElseThrow();
        assertTrue(first.lastReport() > 0);

        projection.appendEvent(reviewId, "integration", "TEST-other", "TEST-other");
        assertEquals(first, reads.find(reviewId).orElseThrow());

        projection.appendEvent(reviewId, "integration", PullRequestEnd.REPORT, "TEST-second");
        assertTrue(reads.find(reviewId).orElseThrow().lastReport() > first.lastReport());
    }

    @Test
    void theRowSaysArchived() {
        long pr = completed(projection);
        String reviewId = ReviewFixtures.reviewIdFor(pr);
        assertEquals(new Row(false, 0), reads.find(reviewId).orElseThrow());
        projection.archiveReview(ReviewFixtures.WS, ReviewFixtures.REPO, pr);
        assertEquals(new Row(true, 0), reads.find(reviewId).orElseThrow());
    }

    @Test
    void aReviewWithNoRowHasNone() {
        assertEquals(Optional.empty(), reads.find("TEST-no-such-review"));
    }
}
