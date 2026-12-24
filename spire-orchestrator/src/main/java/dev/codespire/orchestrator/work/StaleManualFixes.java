package dev.codespire.orchestrator.work;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.jboss.logging.Logger;

/**
 * The {@code /fix} runs of a person that were recorded queued and never started for {@link #STALE_QUEUED}. The process died
 * between the row and the launch, or no run worker takes commands, as in a long drain. Each is marked failed, as a refused
 * dispatch is, so the review fix loop does not wait for it for ever.
 *
 * <p>Its command can still be on the topic, so it is cancelled first, and only what the broker took is withdrawn: a run worker
 * keeps the cancel of a run that it never saw. A cancel that is not sent leaves the row, and the next pass tries again. A
 * cancel that no worker is there to read is lost; that run pushes against the reviewed head and loses to the batch's lease,
 * or wins it and the batch's push is refused.
 */
final class StaleManualFixes {

    /** How long a queued {@code /fix} that never started counts as live. */
    static final String STALE_QUEUED = "interval '30 minutes'";

    private static final Logger LOG = Logger.getLogger(StaleManualFixes.class);

    private final WorkPublicationTransport transport;

    StaleManualFixes(WorkPublicationTransport transport) {
        this.transport = transport;
    }

    /** The send waits for the broker under the caller's locks. That is rare, and a batch beside a live run is worse. */
    void withdraw(Connection c, String reviewId) throws SQLException {
        for (String runId : stale(c, reviewId)) {
            if (isCancelled(runId)) {
                fail(c, runId);
            }
        }
    }

    private static List<String> stale(Connection c, String reviewId) throws SQLException {
        List<String> runs = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT run_id FROM factory_run WHERE kind = 'FIX' AND review_id = ?"
                + " AND status = 'queued' AND agent_started_at IS NULL AND started_at < now() - " + STALE_QUEUED + " FOR UPDATE")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    runs.add(rs.getString(1));
                }
            }
        }
        return runs;
    }

    private boolean isCancelled(String runId) {
        try {
            transport.withdraw(runId);
            return true;
        } catch (IllegalStateException unsent) {
            LOG.warnf(unsent, "the cancel of the fix run %s, which never started, was not sent; the review fix waits for the"
                    + " next pass", runId);
            return false;
        }
    }

    private static void fail(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET status = 'failed', failure_cause = 'DISPATCH_FAILED',"
                + " failure_detail = ?, ended_at = now() WHERE run_id = ?")) {
            ps.setString(1, "Withdrawn: queued for 30 minutes and never started, so the factory's review fix went ahead.");
            ps.setString(2, runId);
            ps.executeUpdate();
        }
    }
}
