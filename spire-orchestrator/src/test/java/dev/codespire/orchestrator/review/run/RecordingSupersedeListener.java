package dev.codespire.orchestrator.review.run;

import dev.codespire.orchestrator.llm.ReviewRuns;

import java.util.List;
import java.util.function.ToIntBiFunction;

/**
 * The real {@link ReviewRunSupersedeListener} for a test outside its package: the round a supersede ended is read with
 * {@code rounds} (the real one reads {@code event_log}), and each cancel is recorded as {@code reviewId@round}.
 */
public final class RecordingSupersedeListener {

    private RecordingSupersedeListener() {
    }

    public static ReviewRunSupersedeListener of(ToIntBiFunction<String, Long> rounds, List<String> cancelled) {
        ReviewRunSupersedeListener listener = new ReviewRunSupersedeListener();
        listener.cancellation = new ReviewRunCancellation() {
            @Override
            public void supersede(String reviewId, int supersededRound) {
                cancelled.add(reviewId + "@" + supersededRound);
            }

            @Override
            public void close(String reviewId) {
                throw new AssertionError("a supersede is not a close");
            }
        };
        // The real one reads event_log (ReviewRunsSupersededRoundTest); every other method would open a database.
        listener.rounds = new ReviewRuns() {
            // Round-aware re-review: the round read reaches this fake; none is known, so the review keeps today's rule.
            @Override
            public java.util.OptionalInt postedReviews(String reviewId) {
                return java.util.OptionalInt.empty();
            }

            @Override
            public int roundSupersededAt(String reviewId, long sequence) {
                return rounds.applyAsInt(reviewId, sequence);
            }

            @Override
            public int roundOrUnknown(String reviewId) {
                throw new AssertionError("the round is read by position");
            }

            @Override
            public int currentRun(String reviewId) {
                throw new AssertionError("the round is read by position");
            }
        };
        return listener;
    }
}
