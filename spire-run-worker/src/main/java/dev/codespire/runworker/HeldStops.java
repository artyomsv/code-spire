package dev.codespire.runworker;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import javax.sql.DataSource;

/**
 * Lets the watchdog stop a held build only while nobody uses it, in this worker or in another one
 * (artyomsv/code-spire#677). A check and a publication are claimed under the build's lock. So one that began is seen here,
 * and one that begins during the stop waits for its end and is not killed by it.
 */
@ApplicationScoped
public class HeldStops {

    @Inject
    DataSource dataSource;

    /**
     * @param staleAfter how long a user may be silent before it counts as dead
     * @return false when the stop did not run: the build is used, or its lock is taken. The next sweep asks again
     * @throws IllegalStateException when nobody can say whether the build is used; the stop did not run
     */
    boolean whileUnused(String heldRunId, Duration staleAfter, Runnable stop) {
        try {
            return BuildTransaction.underTheLock(dataSource, heldRunId, c -> {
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
