package dev.codespire.orchestrator.llm;

import java.util.OptionalInt;

/**
 * A {@link ReviewRuns} test fake that knows no posted reviews, so every review keeps today's rule (round-aware
 * re-review). Fakes extend it instead of overriding {@link #postedReviews} one by one: the real read opens a database.
 * A round is always readable here, and is the one the fake says in {@link #currentRun}.
 */
public class NoRoundRuns extends ReviewRuns {

    @Override
    public OptionalInt postedReviews(String reviewId) {
        return OptionalInt.empty();
    }

    @Override
    public int roundOrUnknown(String reviewId) {
        return currentRun(reviewId);
    }
}
