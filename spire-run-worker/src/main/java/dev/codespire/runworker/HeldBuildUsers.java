package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * One user at a time for a held build's kept work (artyomsv/code-spire#667). A check reads it, a retry or a later plan
 * step starts from it, a publication pushes it, and a retired build's removal deletes it.
 *
 * <p>Every claim that starts such a use takes {@link #lock} first, so of two claims the later one sees the earlier one's
 * row. A check that finds a build on the same work is refused. A build, a publication, a removal or a newer check that
 * finds a check ends it and waits. All of it is decided from the database, never from this process's memory.
 */
@ApplicationScoped
public class HeldBuildUsers {
    private static final Logger LOG = Logger.getLogger(HeldBuildUsers.class);

    /** The detail of a build that started nothing, because a check of the build it starts from did not end. */
    static final String IN_USE = "held_build_in_use";

    /** More than the minute that one removal may take on Kubernetes. */
    static final Duration LIMIT = Duration.ofMinutes(3);

    @Inject
    DataSource dataSource;

    @Inject
    RunRuntime runtime;

    /** Between two looks at a check that is being ended. */
    Duration pause = Duration.ofSeconds(1);

    /**
     * The first statement of a claim's transaction, and its only advisory lock: two of them could wait for each other.
     * The prefix keeps it apart from the orchestrator's own locks in the same database.
     */
    static void lock(Connection claim, String heldRunId) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended('held-build:' || ?, 0))")) {
            ps.setString(1, heldRunId);
            ps.executeQuery().close();
        }
    }

    /** The checks of this held build that have not stored their answer, whichever worker runs them. */
    static List<UUID> runningChecks(Connection c, String heldRunId) throws SQLException {
        List<UUID> attempts = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT attempt_id FROM runworker.work_verify WHERE run_id=? AND state='running'")) {
            ps.setString(1, heldRunId);
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    attempts.add(rows.getObject(1, UUID.class));
                }
            }
        }
        return List.copyOf(attempts);
    }

    /**
     * Whether a check may start, asked under {@link #lock}: the build waits, and no other build starts from it. A
     * successor counts when it is ready too, because its row says so before the build it replaced is retired. A run this
     * database does not know has nothing to protect, and the check itself answers that its checkpoint is missing.
     */
    static boolean mayBeChecked(Connection c, String heldRunId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT NOT EXISTS (SELECT 1 FROM runworker.work_run WHERE run_id=? AND state<>'ready')
                    AND NOT EXISTS (SELECT 1 FROM runworker.work_run
                        WHERE start_from_run_id=? AND state IN ('building','ready'))
                """)) {
            ps.setString(1, heldRunId);
            ps.setString(2, heldRunId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() && row.getBoolean(1);
            }
        }
    }

    /**
     * Ends every check of a held build. The caller's claim is committed, so no further check can start, and every check
     * that claimed before it is seen here.
     *
     * @return false when one of them still runs, or still has something in the runtime, after {@code limit}
     */
    boolean endChecks(String heldRunId, Duration limit) {
        List<UUID> attempts;
        try (Connection c = dataSource.getConnection()) {
            attempts = runningChecks(c, heldRunId);
        } catch (SQLException failure) {
            throw unreadable(failure);
        }
        return end(heldRunId, attempts, limit);
    }

    /** As {@link #endChecks}, for the attempts a newer check found at its claim: a list read later would hold itself. */
    boolean end(String heldRunId, List<UUID> attempts, Duration limit) {
        if (!(runtime instanceof PublicationRuntime publication)) {
            return true; // It holds no build, so it runs no check.
        }
        long deadline = System.nanoTime() + limit.toNanos();
        for (UUID attempt : attempts) {
            if (!end(publication, new Check(heldRunId, attempt), deadline)) {
                LOG.warnf("the check %s of held build %s did not end in time; the build's kept work stays with it",
                        attempt, heldRunId);
                return false;
            }
        }
        return true;
    }

    private record Check(String runId, UUID attempt) {}

    /**
     * Removes the check until its row says that it is over, then once more. Its objects alone prove nothing: the row is
     * committed before the first one exists, so a check with nothing to remove may still be about to make it. The row
     * leaves {@code running} only when the check's own thread has finished with the runtime, or when recovery ended a
     * check that no thread runs.
     */
    private boolean end(PublicationRuntime publication, Check check, long deadline) {
        while (isRunning(check.attempt())) {
            // Asked before the removal: a permit that has run out must not end a check for nothing.
            if (isOver(deadline)) {
                return false;
            }
            removed(publication, check);
            if (!paused()) {
                return false;
            }
        }
        while (!removed(publication, check)) {
            if (isOver(deadline) || !paused()) {
                return false;
            }
        }
        return true;
    }

    /** A removal can fail because the check's own thread removes the same objects, so a failure is tried again. */
    private static boolean removed(PublicationRuntime publication, Check check) {
        try {
            publication.removeVerify(new RunHandle(check.runId(), check.runId()), check.attempt());
            return true;
        } catch (RuntimeException kept) {
            // Class only: a message can quote the unit's decrypted environment.
            LOG.debugf("the check %s of held build %s was not removed (%s)", check.attempt(), check.runId(),
                    kept.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean isOver(long deadline) {
        return System.nanoTime() - deadline >= 0;
    }

    /** @return false when interrupted, with the flag set again */
    private boolean paused() {
        try {
            Thread.sleep(pause);
            return true;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean isRunning(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_verify WHERE attempt_id=? AND state='running'")) {
            ps.setObject(1, attempt);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException failure) {
            throw unreadable(failure);
        }
    }

    private static IllegalStateException unreadable(SQLException failure) {
        return new IllegalStateException("The checks of a held build could not be read", failure);
    }
}
