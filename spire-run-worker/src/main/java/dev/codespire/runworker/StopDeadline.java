package dev.codespire.runworker;

import jakarta.enterprise.context.ApplicationScoped;
import java.time.Duration;
import java.util.function.LongSupplier;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The one end of everything that a stopping worker sends and waits for: the sign-ins ({@link HarnessSignInWorker}) and
 * the read-only runs ({@link ReadOnlyRunShutdown}). {@link StopTime} counts it once, so neither may wait past it.
 */
@ApplicationScoped
public class StopDeadline {

    /** It must stay below the pod's or container's stop grace (90 s). */
    @ConfigProperty(name = "spire.run.shutdown-budget")
    Duration budget;

    /** Replaceable so a test can move the time. */
    LongSupplier nanoTime = System::nanoTime;

    private Long endsAt;

    Duration budget() {
        return budget;
    }

    /** The first part of the stop starts the clock; a later part goes on with what is left. */
    synchronized void begin() {
        if (endsAt == null) {
            endsAt = nanoTime.getAsLong() + budget.toNanos();
        }
    }

    synchronized Duration timeLeft() {
        begin();
        return Duration.ofNanos(Math.max(0, endsAt - nanoTime.getAsLong()));
    }
}
