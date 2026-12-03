package dev.codespire.orchestrator.factory;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * When a limited seat may be used again, read from the numbers the vendor reported on a model answer.
 *
 * <p>Pure: no framework. The header names are recalled, not measured; a name that is not there is
 * simply no source, and the caller falls back to the pool's default rest.
 */
public final class SeatLimitReset {

    /** A reset further away than this is not believed; the next source is tried. */
    static final Duration MAX_AHEAD = Duration.ofDays(8);

    private static final String[] WINDOWS = {"primary", "secondary"};

    private SeatLimitReset() {
    }

    /** The instant to rest the seat until, or null when the numbers name no believable one. */
    public static Instant of(Map<String, Double> numbers, Instant observedAt, Instant now) {
        Instant window = usedUpWindows(numbers, observedAt, now);
        if (window != null) {
            return window;
        }
        Double retryMs = numbers.get("retry-after-ms");
        Instant fromMs = retryMs == null ? null : accept(observedAt.plusMillis(Math.round(retryMs)), now);
        if (fromMs != null) {
            return fromMs;
        }
        return seconds(numbers.get("retry-after"), observedAt, now);
    }

    private static Instant usedUpWindows(Map<String, Double> numbers, Instant observedAt, Instant now) {
        Instant latest = null;
        for (String window : WINDOWS) {
            Double used = numbers.get("x-codex-" + window + "-used-percent");
            if (used == null || used < 100.0) {
                continue;
            }
            Instant reset = resetOf(numbers, "x-codex-" + window, observedAt, now);
            if (reset != null && (latest == null || reset.isAfter(latest))) {
                latest = reset;
            }
        }
        return latest;
    }

    private static Instant resetOf(Map<String, Double> numbers, String prefix, Instant observedAt, Instant now) {
        Instant after = seconds(numbers.get(prefix + "-reset-after-seconds"), observedAt, now);
        if (after != null) {
            return after;
        }
        Double at = numbers.get(prefix + "-reset-at");
        return at == null ? null : accept(Instant.ofEpochSecond(Math.round(at)), now);
    }

    private static Instant seconds(Double value, Instant observedAt, Instant now) {
        return value == null ? null : accept(observedAt.plusMillis(Math.round(value * 1000)), now);
    }

    private static Instant accept(Instant candidate, Instant now) {
        boolean inRange = candidate.isAfter(now) && !candidate.isAfter(now.plus(MAX_AHEAD));
        return inRange ? candidate : null;
    }
}
