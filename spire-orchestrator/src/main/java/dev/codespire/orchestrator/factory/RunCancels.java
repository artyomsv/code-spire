package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.scheduler.Scheduled;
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
 * The cancels that were asked for, stored before they are sent (V181, artyomsv/code-spire#678). A run worker keeps the
 * cancel of a run that it never saw, but it reads the control topic from its own start on. So a cancel that is sent while no
 * worker is up reaches nobody, and the run's command is still there for the worker that comes next.
 *
 * <p>A cancel is sent when it is asked for, again when the run is told as started, and every {@link #AGAIN} while the run
 * waits or works. The end of the run ends that, or {@link #WINDOW} after the request: a command that old is no longer
 * waiting, and a run that starts all the same is still told by its start. A build that waits at its checkpoint gets a cancel
 * that the broker never took once, which binds its later publication, and none again: a repeat could meet a publication that
 * a person allowed since. A cancel twice is the same as once, and it belongs to its run id for good, as it does at the worker.
 */
@ApplicationScoped
public class RunCancels {

    private static final Logger LOG = Logger.getLogger(RunCancels.class);

    private static final String AGAIN = "30 seconds";

    private static final String WINDOW = "1 day";

    private static final String DUE = "SELECT c.run_id FROM run_cancel c JOIN factory_run r ON r.run_id = c.run_id WHERE "
            + FactoryRunProjection.LIVE + " AND (c.sent_at IS NULL OR r.status <> '" + FactoryRunProjection.AWAITING_DELIVERY
            + "' AND c.sent_at < now() - interval '" + AGAIN + "' AND c.requested_at > now() - interval '" + WINDOW + "')"
            + " ORDER BY c.sent_at NULLS FIRST, c.requested_at LIMIT 20";

    @Inject
    DataSource dataSource;

    @Inject
    RunCommandEmitter emitter;

    /** Stores the cancel, then tries to send it. One that the broker does not take now is sent by {@link #sweep}. */
    public void request(String runId, String reason) {
        try (Connection c = dataSource.getConnection()) {
            record(c, runId, reason);
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
        send(runId);
    }

    /** In the caller's transaction, and sent by nobody before its commit. The caller sends it then, or {@link #sweep} does. */
    public static void record(Connection c, String runId, String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO run_cancel(run_id, reason) VALUES (?, ?)"
                + " ON CONFLICT (run_id) DO UPDATE SET reason = EXCLUDED.reason, requested_at = now(), sent_at = NULL")) {
            ps.setString(1, runId);
            ps.setString(2, reason);
            ps.executeUpdate();
        }
    }

    /** The run is told as started: a worker has it that may not have been there when its cancel went out. */
    public void started(String runId) {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("UPDATE run_cancel SET sent_at = NULL WHERE run_id = ?")) {
            ps.setString(1, runId);
            if (ps.executeUpdate() == 0) {
                return; // Nobody cancelled it, as nearly always.
            }
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
        send(runId);
    }

    /**
     * Sends the stored cancel of a run. No connection is held while the broker is waited for.
     *
     * @return whether the broker took it now; a broker that did not is no exception
     */
    public boolean send(String runId) {
        String reason = reasonOf(runId);
        if (reason == null || !isTaken(new RunCommand.CancelRun(runId, reason))) {
            return false;
        }
        markSent(runId);
        return true;
    }

    private boolean isTaken(RunCommand.CancelRun cancel) {
        try {
            emitter.control(cancel);
            return true;
        } catch (RuntimeException unsent) {
            LOG.warnf(unsent, "the cancel of run %s was not sent; it is stored and is sent again", cancel.runId());
            return false;
        }
    }

    /** It ends at the first one that is not sent: each more would wait for the same broker. */
    @Scheduled(every = "${spire.run-cancel-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void sweep() {
        for (String runId : due()) {
            if (!send(runId)) {
                return;
            }
        }
    }

    private List<String> due() {
        List<String> due = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(DUE);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                due.add(rs.getString(1));
            }
            return due;
        } catch (SQLException failure) {
            throw new IllegalStateException("the stored cancels could not be read", failure);
        }
    }

    private String reasonOf(String runId) {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT reason FROM run_cancel WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
    }

    private void markSent(String runId) {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("UPDATE run_cancel SET sent_at = now() WHERE run_id = ?")) {
            ps.setString(1, runId);
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
    }

    private static IllegalStateException failed(String runId, SQLException failure) {
        return new IllegalStateException("the cancel of run " + runId + " could not be stored or read", failure);
    }
}
