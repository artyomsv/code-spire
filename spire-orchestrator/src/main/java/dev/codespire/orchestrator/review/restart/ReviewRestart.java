package dev.codespire.orchestrator.review.restart;

import java.time.Instant;

/**
 * The restart of one failed round (V139 {@code review_restart}): the failure it answers ({@code head}, {@code round}),
 * which restart of its series it is ({@code number}, 1 the first), when the series began, and when it is due.
 */
public record ReviewRestart(Failure failure, int number, Instant since, Instant dueAt, State state) {

    /** The failed round a restart answers. */
    public record Failure(String reviewId, String head, int round) {
    }

    /** {@code SCHEDULED} waits for its time, {@code STARTING} is claimed, {@code STARTED} made its round. */
    public enum State { SCHEDULED, STARTING, STARTED, ENDED }

    /** Why a series ended without another round. */
    public enum EndReason { MAXIMUM, WINDOW, SWITCHED_OFF, CANCELLED, MOVED_ON }

    public String reviewId() {
        return failure.reviewId();
    }

    public String head() {
        return failure.head();
    }

    public int round() {
        return failure.round();
    }
}
