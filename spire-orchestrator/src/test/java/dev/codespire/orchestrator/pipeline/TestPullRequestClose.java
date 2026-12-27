package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.NoReviewRunCancellation;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;

import java.util.function.Supplier;

/** The real {@link PullRequestClose} over a test's own fakes, with a round lock that opens no connection. */
final class TestPullRequestClose {

    private TestPullRequestClose() {
    }

    /** For a test that does not look at the review's harness runs. */
    static PullRequestClose of(ReviewLifecycleService lifecycle, ReviewProjection projection) {
        return of(lifecycle, projection, new NoReviewRunCancellation());
    }

    static PullRequestClose of(ReviewLifecycleService lifecycle, ReviewProjection projection,
                               ReviewRunCancellation reviewRuns) {
        PullRequestClose closes = new PullRequestClose();
        closes.lifecycle = lifecycle;
        closes.projection = projection;
        closes.reviewRuns = reviewRuns;
        closes.reads = new FakeCloseReads();
        closes.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
        return closes;
    }
}
