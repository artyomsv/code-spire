package dev.codespire.orchestrator.review.run;

import dev.codespire.orchestrator.readmodel.ReviewProjection;

/**
 * A harness review run's wall clock, scaled with the change under review (review quality increment 6c). Pure.
 *
 * <p>The base is today's flat bound ({@code review-wall-clock-seconds}, 900); each KiB of diff adds
 * {@link #SECONDS_PER_KIB} seconds, up to the ceiling ({@code review-wall-clock-max-seconds}, 1800, which the run
 * worker's own {@code max-wall-clock-seconds} must also allow). A truncated diff measured only its kept part, so it
 * gets the ceiling; an unknown size (an older round, a row not yet written) gets the base, as before.
 */
public final class ReviewWallClock {

    /** Seconds added per KiB of diff: a 100 KiB change gets five more minutes, a 300 KiB one the ceiling. */
    static final long SECONDS_PER_KIB = 3;

    private ReviewWallClock() {
    }

    /** The run's wall clock: within {@code [base, max]}; the base when the size is unknown. */
    public static long seconds(ReviewProjection.DiffSize size, long base, long max) {
        if (size == null) {
            return base;
        }
        if (size.truncated()) {
            return max;
        }
        long kib = (Math.max(0, size.bytes()) + 1023) / 1024;
        return Math.min(max, base + SECONDS_PER_KIB * kib);
    }
}
