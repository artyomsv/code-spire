package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import javax.sql.DataSource;

/**
 * Lets the watchdog stop a held build only while nobody uses it, in this worker or in another one
 * (artyomsv/code-spire#677). A check and a publication are claimed under a lock that the stop takes too. So one that began is
 * seen here, and one that begins on this host during the stop waits for its end and is not killed by it.
 */
@ApplicationScoped
public class HeldStops {

    @Inject
    DataSource dataSource;

    @Inject
    RunHost host;

    /**
     * Stops what still works of a held build that nobody uses. An abandoned build may still be running, but its checkpoint
     * stays held: no ordinary salvage, terminal failure or deletion can stand in for a delivery decision.
     *
     * @return whether the unit is a held build. The watchdog then leaves it, stopped or not
     */
    boolean keeps(RunRuntime runtime, RunHandle unit, Duration staleAfter) {
        if (!(runtime instanceof PublicationRuntime publication) || !publication.publicationHeld(unit)) {
            return false;
        }
        whileUnused(unit.runId(), staleAfter, () -> new HeldStop(publication).stop(unit));
        return true;
    }

    /**
     * @param staleAfter how long a user may be silent before it counts as dead
     * @return false when the stop did not run: the build is used, or its lock is taken. The next sweep asks again
     * @throws IllegalStateException when nobody can say whether the build is used; the stop did not run
     */
    boolean whileUnused(String heldRunId, Duration staleAfter, Runnable stop) {
        try {
            return BuildTransaction.under(dataSource, c -> HeldBuildRows.lockForRemoval(c, host, heldRunId), c -> {
                if (HeldBuildRows.isInUse(c, heldRunId, staleAfter)) {
                    return false;
                }
                stop.run();
                return true;
            });
        } catch (SQLException unreadable) {
            throw new IllegalStateException("The users of a held build could not be read", unreadable);
        }
    }
}
