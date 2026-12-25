package dev.codespire.orchestrator.work;

import dev.codespire.contract.store.HostPlace;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * A delivery whose build is on a host with no run worker at work. A permit that nobody takes stops the item when it ends, so no
 * permit goes out: the delivery waits, with a reason on its row, and goes on by itself when a worker of that host reports.
 *
 * <p>Slots do not count here. A worker whose build lane is off, or that drains, still publishes. A host that got a new name
 * tells it itself: its run worker reports each waiting build that is on its own disk.
 */
@ApplicationScoped
public class WorkDeliveryHosts {

    /** On {@code work_delivery_effect.reason}. The item page and the bell read it. */
    static final String REASON = "build_host_away";

    /** One bind for the silence and one for the run. No row when no run worker ever reported. */
    private static final String WORKERS = "SELECT r.held_host, w.host,"
            + " NOT w.is_stopped AND w.seen_at > now() - make_interval(secs => ?) AS is_at_work"
            + " FROM factory_run r CROSS JOIN run_worker w WHERE r.run_id = ?";

    @Inject
    DataSource dataSource;

    /** Asked before a permit is made. @return whether this delivery must wait */
    boolean mustWait(UUID attempt, String runId) {
        try (Connection c = dataSource.getConnection()) {
            if (!isAway(c, runId)) {
                return false;
            }
            note(c, attempt);
            return true;
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private static boolean isAway(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(WORKERS)) {
            ps.setDouble(1, FactorySlots.WORKER_SILENCE.toSeconds());
            ps.setString(2, runId);
            try (ResultSet rs = ps.executeQuery()) {
                boolean isAnyKnown = false;
                while (rs.next()) {
                    isAnyKnown = true;
                    if (rs.getBoolean("is_at_work") && HostPlace.admits(rs.getString("held_host"), rs.getString("host"))) {
                        return false;
                    }
                }
                return isAnyKnown;
            }
        }
    }

    /** It steps aside for a minute, as one does that waits for a store: a pass takes only the oldest few. */
    private static void note(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_delivery_effect SET reason = ?,"
                + " not_before = now() + INTERVAL '1 minute' WHERE attempt_id = ? AND state = 'pending'")) {
            ps.setString(1, REASON);
            ps.setObject(2, attempt);
            ps.executeUpdate();
        }
    }
}
