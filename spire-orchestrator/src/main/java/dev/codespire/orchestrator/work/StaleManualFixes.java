package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunCancels;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The {@code /fix} runs of a person that were recorded queued and are {@link #STALE}: not started for 30 minutes. The process
 * died between the row and the launch, or no run worker had a slot for them, as in a long drain. A review fix takes their
 * place, and each is then marked failed, as a refused dispatch is, so the loop does not wait for it for ever.
 *
 * <p>Its command can still be on the topic, so it is cancelled too. The mark, the cancel ({@link RunCancels}) and the batch
 * are one transaction: either all of them are there, or the {@code /fix} keeps its place. Nothing is sent before the commit.
 * Then {@link #holdsBack} sends the cancels, and the batch's run is not dispatched before the broker has all of them.
 *
 * <p>A worker can still start such a run when none was up to read the cancel. Its start opens the row again, the cancel is
 * sent once more, and a batch that was not dispatched yet waits for the end of that run.
 */
@ApplicationScoped
public class StaleManualFixes {

    /** A condition on {@code factory_run}. */
    static final String STALE = "status = 'queued' AND agent_started_at IS NULL AND started_at < now() - interval '30 minutes'";

    private static final Logger LOG = Logger.getLogger(StaleManualFixes.class);

    private static final String WITHDRAWN = "Withdrawn: queued for 30 minutes and never started, so the factory's review fix took"
            + " its place.";

    private static final String REASON = "This fix did not start in time, and an automatic fix takes its place";

    @Inject
    DataSource dataSource;

    @Inject
    RunCancels cancels;

    private record Withdrawn(String runId, boolean isCancelSent, boolean isEnded) {
    }

    /** In the transaction that records the batch. A run whose start is stored meanwhile is not {@link #STALE} and is left. */
    static void withdraw(Connection c, String reviewId) throws SQLException {
        for (String runId : failed(c, reviewId)) {
            RunCancels.record(c, runId, REASON);
        }
    }

    private static List<String> failed(Connection c, String reviewId) throws SQLException {
        List<String> runs = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET status = 'failed', failure_cause = 'DISPATCH_FAILED',"
                + " failure_detail = ?, ended_at = now() WHERE kind = 'FIX' AND review_id = ? AND " + STALE + " RETURNING run_id")) {
            ps.setString(1, WITHDRAWN);
            ps.setString(2, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    runs.add(rs.getString(1));
                }
            }
        }
        return runs;
    }

    /**
     * Sends what is left to send of the cancels that this item's batch recorded.
     *
     * @return whether the batch's run must wait: a cancel was not taken, or a worker has such a run now
     */
    boolean holdsBack(String itemId) {
        for (Withdrawn run : withdrawnFor(itemId)) {
            if (!run.isCancelSent() && !cancels.send(run.runId())) {
                return true;
            }
            if (!run.isEnded()) {
                LOG.infof("the review fix of %s waits: a worker started the withdrawn run %s, which is cancelled", itemId, run.runId());
                return true;
            }
        }
        return false;
    }

    private List<Withdrawn> withdrawnFor(String itemId) {
        List<Withdrawn> runs = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT c.run_id, c.sent_at IS NOT NULL, r.ended_at IS NOT NULL FROM run_cancel c JOIN factory_run r ON r.run_id = c.run_id"
                        + " WHERE r.kind = 'FIX' AND r.review_id IN (SELECT f.review_id FROM work_review_fix f WHERE f.work_item_id = ?"
                        + " AND f.state = 'fixing') AND " + FactoryRunProjection.LIVE + " ORDER BY c.requested_at, c.run_id")) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    runs.add(new Withdrawn(rs.getString(1), rs.getBoolean(2), rs.getBoolean(3)));
                }
            }
            return runs;
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }
}
