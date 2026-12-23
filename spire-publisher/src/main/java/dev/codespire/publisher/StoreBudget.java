package dev.codespire.publisher;

import java.time.Duration;
import java.util.Map;
import java.util.function.LongSupplier;

/** The time that this process may use for the build store, counted from its own start. */
final class StoreBudget {

    static final String VARIABLE = "SPIRE_STORE_BUDGET_SECONDS";

    private static final Duration DEFAULT = Duration.ofMinutes(10);

    private final LongSupplier nanos;

    private final long end;

    private StoreBudget(LongSupplier nanos, Duration whole) {
        this.nanos = nanos;
        this.end = nanos.getAsLong() + whole.toNanos();
    }

    /** @throws IllegalArgumentException when the variable is set and is no whole number */
    static StoreBudget startedNow(Map<String, String> env) {
        String seconds = env.get(VARIABLE);
        if (seconds == null || seconds.isBlank()) {
            return of(DEFAULT, System::nanoTime);
        }
        try {
            return of(Duration.ofSeconds(Long.parseLong(seconds.strip())), System::nanoTime);
        } catch (NumberFormatException | ArithmeticException notANumber) {
            throw new IllegalArgumentException(VARIABLE + " is not a number of seconds");
        }
    }

    static StoreBudget of(Duration whole, LongSupplier nanos) {
        return new StoreBudget(nanos, whole);
    }

    /** @throws StoreUnavailableException when nothing is left */
    Duration left() throws StoreUnavailableException {
        long left = end - nanos.getAsLong();
        if (left <= 0) {
            throw new StoreUnavailableException(StoreUnavailableException.NO_TIME);
        }
        return Duration.ofNanos(left);
    }
}
