package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import org.jboss.logging.Logger;

/**
 * The watchdog's stop of a held build that nobody executes. The build waits for a decision, for days if need be, and
 * the sweep meets it every time.
 *
 * <p>The stop is asked for at every sweep, whatever the look before it says: a look decides only what is logged, so a
 * wrong one can never leave a process alone. A build with nothing left to stop is passed by in silence.
 */
final class HeldStop {

    private static final Logger LOG = Logger.getLogger(HeldStop.class);

    static final String STOPPED = "publication is held; stopped the abandoned processes and retained their workspace";

    static final String STILL_RUNNING =
            "publication is held, but its abandoned processes are not all known to have stopped; the next sweep tries again";

    private final PublicationRuntime runtime;

    HeldStop(PublicationRuntime runtime) {
        this.runtime = runtime;
    }

    void stop(RunHandle unit) {
        boolean wasLive = isLive(unit);
        try {
            runtime.cancel(unit);
        } catch (RuntimeException e) {
            LOG.errorf(e, "the held sandbox could not be stopped (%s)", e.getClass().getSimpleName());
        }
        if (wasLive) {
            LOG.warn(isLive(unit) ? STILL_RUNNING : STOPPED);
        }
    }

    /** A unit that cannot be looked at counts as live: silence would hide it. */
    private boolean isLive(RunHandle unit) {
        try {
            return runtime.hasLiveProcess(unit);
        } catch (RuntimeException unreadable) {
            LOG.warnf("whether the held sandbox still runs could not be read (%s)",
                    unreadable.getClass().getSimpleName());
            return true;
        }
    }
}
