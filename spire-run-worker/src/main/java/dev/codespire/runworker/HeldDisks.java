package dev.codespire.runworker;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** The disks of builds that a build store has too. Only a build that waits: the disk of a finished one goes with its release. */
@ApplicationScoped
public class HeldDisks {

    /** For each lock. Whoever has it uses the build, and the next pass asks again. */
    private static final Duration LOCK_WAIT = Duration.ofSeconds(1);

    /** PostgreSQL's code for a lock that was not free within {@code lock_timeout}. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    /**
     * A removal may take minutes, so it waits until the orchestrator has the ready of the build. A ready that was not sent is
     * sent again by each pass, also one of an older worker.
     */
    private static final String OWED = "stored_at IS NOT NULL AND handoff_dropped_at IS NULL AND state='ready'"
            + " AND ready_sent_at IS NOT NULL";

    @Inject
    DataSource dataSource;

    /** The disk of a build is removed by a worker of the host that has it. Any other one would find nothing and record that. */
    @Inject
    RunHost host;

    @ConfigProperty(name = "spire.run.orphan-stale-after-seconds")
    long staleAfterSeconds;

    /**
     * Builds of this host: the least recently tried first, each stamped as tried now. One that was tried less than a minute
     * ago waits, because a try may read a whole object. The builds of one pass get the same stamp and the pass may end
     * before the last of them, so the order among them is a new one each time.
     */
    List<String> owed() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                WITH due AS (
                    SELECT run_id,release_checked_at AS tried FROM runworker.work_run WHERE %s AND %s
                        AND (release_checked_at IS NULL OR release_checked_at < now() - interval '1 minute')
                    ORDER BY release_checked_at NULLS FIRST,random() LIMIT ? FOR UPDATE SKIP LOCKED),
                stamped AS (
                    UPDATE runworker.work_run w SET release_checked_at=now() FROM due WHERE w.run_id=due.run_id
                    RETURNING w.run_id,due.tried)
                SELECT run_id FROM stamped ORDER BY tried NULLS FIRST,random()
                """.formatted(OWED, HeldHosts.IS_HERE))) {
            ps.setString(1, host.id());
            ps.setInt(2, HeldObjects.BATCH);
            List<String> runs = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    runs.add(rows.getString(1));
                }
            }
            return List.copyOf(runs);
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /**
     * Removes the disk of a build that nobody uses, and records it, all under {@link HeldBuildRows#lockForRemoval}: a check, a
     * next step and a publication on this host take the same lock before they start, so none of them can begin to read a disk
     * that goes. Another host reads the build from its store. Its check still keeps the disk until it ends, because another
     * name can be one of this host. When it publishes meanwhile, nothing is recorded here, and a later pass or the release
     * does that.
     *
     * @param removal says whether the disk is gone
     * @return false when somebody uses the build, when it is on another host, or when the disk was not removed
     */
    boolean drop(String runId, BooleanSupplier removal) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            boolean isDropped = false;
            try {
                isDropped = isUnused(c, runId) && removal.getAsBoolean() && isRecorded(c, runId);
            } finally {
                if (!isDropped) {
                    c.rollback();
                }
            }
            c.commit();
            return isDropped;
        } catch (SQLException e) {
            if (LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
                return false;
            }
            throw failed(e);
        }
    }

    private boolean isUnused(Connection c, String runId) throws SQLException {
        HeldBuildRows.limitLockWaits(c, LOCK_WAIT);
        HeldBuildRows.lockForRemoval(c, host, runId);
        return isOwed(c, runId) && HeldBuildRows.owedChecks(c, host, runId).isEmpty()
                && !HeldBuildRows.isBeingChecked(c, runId, staleAfterSeconds) && !HeldBuildRows.hasSuccessor(c, runId);
    }

    /** Asked before the removal: the disk of a build that no store confirmed is its only copy. */
    private boolean isOwed(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_run WHERE run_id=? AND " + OWED + " AND " + HeldHosts.IS_HERE)) {
            ps.setString(1, runId);
            ps.setString(2, host.id());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    private static boolean isRecorded(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET handoff_dropped_at=now() WHERE run_id=? AND " + OWED)) {
            ps.setString(1, runId);
            return ps.executeUpdate() == 1;
        }
    }

    private static IllegalStateException failed(SQLException e) {
        return new IllegalStateException("The disk of a finished build could not be read or recorded", e);
    }
}
