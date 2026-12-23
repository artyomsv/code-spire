package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import java.util.Objects;
import java.util.stream.Stream;
import org.jboss.logging.Logger;

/**
 * The watchdog's stop of a held build that nobody executes. The build waits for a decision, for days if need be, and
 * the sweep meets it every time.
 *
 * <p>The stop is asked for at every sweep, whatever the look before it says: a look decides only what is logged, so a
 * wrong one can never leave a process alone. A build with nothing left to stop is passed by in silence, and any other
 * sweep of it says one line.
 *
 * <p>A check or a publication of the same build may begin while the runtime is asked. So "nobody executes it" and the
 * stop are one step ({@link RunRegistry#stopUnowned}); the slow looks are outside it.
 */
final class HeldStop {

    private static final Logger LOG = Logger.getLogger(HeldStop.class);

    static final String STOPPED = "publication is held; stopped the abandoned processes and retained their workspace";

    static final String STILL_RUNNING =
            "publication is held, but its abandoned processes are not all known to have stopped; the next sweep tries again";

    static final String UNKNOWN_BEFORE = "publication is held and nothing of it runs now; whether something ran before"
            + " this stop could not be read";

    private final PublicationRuntime runtime;

    private final RunRegistry registry;

    HeldStop(PublicationRuntime runtime, RunRegistry registry) {
        this.runtime = runtime;
        this.registry = registry;
    }

    private enum Sight { LIVE, IDLE, UNKNOWN }

    /** @param fault why the runtime could not say, or null when it did */
    private record Look(Sight sight, RuntimeException fault) {
    }

    void stop(RunHandle unit) {
        Look before = look(unit);
        RuntimeException refused = null;
        try {
            if (!registry.stopUnowned(unit.runId(), () -> runtime.cancel(unit))) {
                return; // Somebody uses it by now, and what the look saw may be theirs.
            }
        } catch (RuntimeException fault) {
            refused = fault;
        }
        if (before.sight() == Sight.IDLE && refused == null) {
            return;
        }
        Look after = look(unit);
        if (registry.isExecuting(unit.runId())) {
            after = new Look(Sight.UNKNOWN, null); // It may have seen a new user's process.
        }
        // One line for one stop, with the fault that explains it best.
        RuntimeException fault = Stream.of(refused, after.fault(), before.fault())
                .filter(Objects::nonNull).findFirst().orElse(null);
        LOG.warn(saying(before, refused, after), fault);
    }

    private static String saying(Look before, RuntimeException refused, Look after) {
        if (refused != null || after.sight() != Sight.IDLE) {
            return STILL_RUNNING;
        }
        return before.sight() == Sight.LIVE ? STOPPED : UNKNOWN_BEFORE;
    }

    private Look look(RunHandle unit) {
        try {
            return new Look(runtime.hasLiveProcess(unit) ? Sight.LIVE : Sight.IDLE, null);
        } catch (RuntimeException unreadable) {
            return new Look(Sight.UNKNOWN, unreadable);
        }
    }
}
