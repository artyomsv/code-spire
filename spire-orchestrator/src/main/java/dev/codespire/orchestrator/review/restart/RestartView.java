package dev.codespire.orchestrator.review.restart;

import java.time.Instant;

/**
 * The automatic restart of a failed review as its page shows it: {@code state} is {@code scheduled}, {@code starting} or
 * {@code ended}; {@code endReason} says why an ended one made no round. {@code number} is this restart's place in its
 * series, so {@code number - 1} restarts were made before it.
 */
public record RestartView(String state, int number, int maximum, Instant dueAt, String endReason) {
}
