package dev.codespire.runtime;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * The last usage and limit numbers a model proxy logged (a {@code spire-limit} line): when it saw them and the
 * lower-case header names with their numeric values. At most {@link #MAX_NUMBERS} pairs, as the proxy writes.
 */
public record ModelLimits(Instant observedAt, Map<String, Double> numbers) {

    public static final int MAX_NUMBERS = 16;

    public ModelLimits {
        Objects.requireNonNull(observedAt, "observedAt");
        numbers = Map.copyOf(Objects.requireNonNull(numbers, "numbers"));
        if (numbers.size() > MAX_NUMBERS) {
            throw new IllegalArgumentException("a limit line carries at most " + MAX_NUMBERS + " numbers, not "
                    + numbers.size());
        }
    }
}
