package dev.codespire.publisher;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.function.LongSupplier;

/** The time that this process may use for the build store, counted from its own start. */
final class StoreBudget {

    static final String VARIABLE = "SPIRE_STORE_BUDGET_SECONDS";

    /**
     * The moment when the work must have ended, whenever this process started: seconds since 1970, by the clock of whoever
     * started the container. That clock and this one can differ, so it only ever makes the time shorter: a clock here that
     * is late leaves the limit of {@link #VARIABLE}, and one that is early ends the work too soon, which costs the copy and
     * not the build.
     */
    static final String UNTIL = "SPIRE_STORE_UNTIL_EPOCH_SECONDS";

    private static final Duration DEFAULT = Duration.ofMinutes(10);

    private final LongSupplier nanos;

    private final long end;

    private StoreBudget(LongSupplier nanos, Duration whole) {
        this.nanos = nanos;
        this.end = nanos.getAsLong() + whole.toNanos();
    }

    /** @throws IllegalArgumentException when a variable is set and is no whole number */
    static StoreBudget startedNow(Map<String, String> env) {
        return startedNow(env, Clock.systemUTC());
    }

    /** The clock is read once, so one that is corrected later changes nothing. */
    static StoreBudget startedNow(Map<String, String> env, Clock clock) {
        try {
            long seconds = number(env, VARIABLE, DEFAULT.toSeconds());
            long now = clock.instant().getEpochSecond();
            long untilTheEnd = Math.subtractExact(number(env, UNTIL, Long.MAX_VALUE), now);
            return of(Duration.ofSeconds(Math.max(0, Math.min(seconds, untilTheEnd))), System::nanoTime);
        } catch (NumberFormatException | ArithmeticException notANumber) {
            throw new IllegalArgumentException(VARIABLE + " or " + UNTIL + " is not a number of seconds");
        }
    }

    private static long number(Map<String, String> env, String name, long unset) {
        String value = env.get(name);
        return value == null || value.isBlank() ? unset : Long.parseLong(value.strip());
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
