package dev.codespire.orchestrator.settings;

import java.time.Duration;
import java.util.Optional;

/**
 * When a review starts again by itself (Settings → General, "Automatic restart"): a skipped one once its checks pass, a
 * failed one when its cause can go away. The interval and the window serve both; the maximum counts the restarts of
 * failed reviews on one commit. Spec: docs/superpowers/specs/2026-12-12-automatic-review-restart-design.md §7.
 */
public record AutomaticRestart(boolean skipped, boolean failed, int intervalMinutes, int windowHours, int maximum) {

    public static final AutomaticRestart DEFAULT = new AutomaticRestart(true, true, 15, 24, 3);

    static final int MIN_INTERVAL_MINUTES = 5;
    static final int MAX_INTERVAL_MINUTES = 1440;
    static final int MIN_WINDOW_HOURS = 1;
    static final int MAX_WINDOW_HOURS = 168;
    static final int MIN_RESTARTS = 1;
    static final int MAX_RESTARTS = 10;

    static final String INTERVAL_REFUSED = "Check every: enter a whole number from 5 to 1440 minutes.";
    static final String WINDOW_REFUSED = "Stop checking after: enter a whole number from 1 to 168 hours.";
    static final String MAXIMUM_REFUSED = "Maximum restarts: enter a whole number from 1 to 10.";
    static final String INTERVAL_PAST_WINDOW = "Check every must not be longer than Stop checking after.";

    public Duration interval() {
        return Duration.ofMinutes(intervalMinutes);
    }

    public Duration window() {
        return Duration.ofHours(windowHours);
    }

    /** Why these values are not accepted, as the settings screen shows it, or empty when they are. */
    public Optional<String> refusal() {
        if (outside(intervalMinutes, MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)) return Optional.of(INTERVAL_REFUSED);
        if (outside(windowHours, MIN_WINDOW_HOURS, MAX_WINDOW_HOURS)) return Optional.of(WINDOW_REFUSED);
        if (outside(maximum, MIN_RESTARTS, MAX_RESTARTS)) return Optional.of(MAXIMUM_REFUSED);
        return interval().compareTo(window()) > 0 ? Optional.of(INTERVAL_PAST_WINDOW) : Optional.empty();
    }

    private static boolean outside(int value, int lowest, int highest) {
        return value < lowest || value > highest;
    }
}
