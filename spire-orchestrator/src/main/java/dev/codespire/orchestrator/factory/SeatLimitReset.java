package dev.codespire.orchestrator.factory;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;

/**
 * When a limited seat may be used again, read from the numbers the vendor reported on a model answer.
 *
 * <p>Pure: no framework. The header names are recalled, not measured; a name that is not there is
 * simply no source, and the caller falls back to the pool's default rest. An extreme or overflowing
 * value is no source either and never throws: a seat that hit its limit must always rest.
 */
public final class SeatLimitReset {

    /** A reset further away than this is not believed; the next source is tried. */
    static final Duration MAX_AHEAD = Duration.ofDays(8);

    private static final String[] WINDOWS = {"primary", "secondary"};

    private SeatLimitReset() {
    }

    /** The two instants every source is measured against. */
    private record Basis(Instant observedAt, Instant now) {

        /** {@code observedAt + seconds}, if that is a believable future time; otherwise null. */
        Instant afterSeconds(Double seconds) {
            return seconds == null ? null : after(seconds * 1000);
        }

        Instant afterMillis(Double millis) {
            return millis == null ? null : after(millis);
        }

        Instant atEpochSecond(Double epochSecond) {
            return epochSecond == null ? null : accept(() -> Instant.ofEpochSecond(Math.round(epochSecond)));
        }

        private Instant after(double millis) {
            return accept(() -> observedAt.plusMillis(Math.round(millis)));
        }

        private Instant accept(Supplier<Instant> candidate) {
            try {
                Instant at = candidate.get();
                boolean inRange = at.isAfter(now) && !at.isAfter(now.plus(MAX_AHEAD));
                return inRange ? at : null;
            } catch (ArithmeticException | DateTimeException e) {
                return null;
            }
        }
    }

    /** The instant to rest the seat until, or null when the numbers name no believable one. */
    public static Instant of(Map<String, Double> numbers, Instant observedAt, Instant now) {
        Basis basis = new Basis(observedAt, now);
        Instant window = usedUpWindows(numbers, basis);
        if (window != null) {
            return window;
        }
        Instant fromMillis = basis.afterMillis(numbers.get("retry-after-ms"));
        return fromMillis != null ? fromMillis : basis.afterSeconds(numbers.get("retry-after"));
    }

    private static Instant usedUpWindows(Map<String, Double> numbers, Basis basis) {
        Instant latest = null;
        for (String window : WINDOWS) {
            String prefix = "x-codex-" + window;
            Double used = numbers.get(prefix + "-used-percent");
            if (used == null || used < 100.0) {
                continue;
            }
            Instant reset = resetOf(numbers, prefix, basis);
            if (reset != null && (latest == null || reset.isAfter(latest))) {
                latest = reset;
            }
        }
        return latest;
    }

    private static Instant resetOf(Map<String, Double> numbers, String prefix, Basis basis) {
        Instant after = basis.afterSeconds(numbers.get(prefix + "-reset-after-seconds"));
        return after != null ? after : basis.atEpochSecond(numbers.get(prefix + "-reset-at"));
    }
}
