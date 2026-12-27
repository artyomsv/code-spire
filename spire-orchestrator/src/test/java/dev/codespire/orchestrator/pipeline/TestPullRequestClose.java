package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;

import java.util.function.Supplier;

/** The real {@link PullRequestClose} over a test's own fakes, with a round lock that opens no connection. */
public final class TestPullRequestClose {

    private TestPullRequestClose() {
    }

    public static PullRequestClose of(ReviewLifecycleService lifecycle, ReviewProjection projection,
                                      ReviewRunCancellation reviewRuns, PullRequestCloseReads reads) {
        PullRequestClose closes = new PullRequestClose();
        closes.lifecycle = lifecycle;
        closes.projection = projection;
        closes.reviewRuns = reviewRuns;
        closes.reads = reads;
        closes.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
        return closes;
    }
}
