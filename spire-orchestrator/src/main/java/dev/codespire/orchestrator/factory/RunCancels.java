package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The cancels that were asked for, stored before they are sent (V181, artyomsv/code-spire#678). A run worker keeps the
 * cancel of a run that it never saw, but it reads the control topic from its own start on. So a cancel that is sent while no
 * worker is up reaches nobody, and the run's command is still there for the worker that comes next.
 *
 * <p>A cancel is sent when it is asked for, soon again when the run is told as started, and every 30 seconds while the run
 * waits or works. The end of the run ends that, or {@link #WINDOW} after the request: a command that old is no longer
 * waiting, and a run that starts all the same is still told by its start. A build that waits at its checkpoint gets a cancel
 * that the broker never took once, which binds its later publication, and none again: a repeat could meet a publication that
 * a person allowed since. A cancel twice is the same as once, and it belongs to its run id for good, as it does at the worker.
 *
 * <p>This is for the runs that a person or a review fix cancels. A harness review's cancel is sent once and not stored.
 */
@ApplicationScoped
public class RunCancels {

    private static final Logger LOG = Logger.getLogger(RunCancels.class);

    /** Far below the size of a message, so a cancel that is stored can always be sent. */
    static final int MAX_REASON_CHARS = 2_000;

    private static final String WINDOW = "1 day";

    private static final String DUE = "SELECT c.run_id FROM run_cancel c JOIN factory_run r ON r.run_id = c.run_id WHERE "
            + FactoryRunProjection.LIVE + " AND (c.sent_at IS NULL OR r.status <> '" + FactoryRunProjection.AWAITING_DELIVERY
            + "' AND c.requested_at > now() - interval '" + WINDOW + "') AND c.next_try_at <= now()"
            + " ORDER BY c.next_try_at, c.requested_at LIMIT 20";

    /**
     * The run's row is locked before the cancel's own, as a review fix that withdraws the run does ({@link #record} with
     * that lock already held). The foreign key alone would lock it after, and the two could wait for each other.
     */
    private static final String STORE = "WITH run AS (SELECT run_id FROM factory_run WHERE run_id = ? FOR KEY SHARE)"
            + " INSERT INTO run_cancel(run_id, reason) SELECT run_id, CAST(? AS TEXT) FROM run"
            + " ON CONFLICT (run_id) DO UPDATE SET reason = EXCLUDED.reason, requested_at = now(), sent_at = NULL,"
            + " next_try_at = now()";

    /**
     * What the broker did with a cancel. REFUSED is this one message for certain, and says nothing about the next one. Each
     * moves the cancel in the line, but only from the place that was read: a start may have made it due again meanwhile.
     */
    private enum Sent {
        TAKEN("UPDATE run_cancel SET sent_at = now(), next_try_at = now() + interval '30 seconds'"
                + " WHERE run_id = ? AND next_try_at = ?"),
        REFUSED("UPDATE run_cancel SET next_try_at = now() + interval '30 seconds' WHERE run_id = ? AND next_try_at = ?"),
        /** Still due, behind the others that are. */
        NOT_TAKEN("UPDATE run_cancel SET next_try_at = now() WHERE run_id = ? AND next_try_at = ?");

        private final String move;

        Sent(String move) {
            this.move = move;
        }
    }

    private record Stored(String runId, String reason, Timestamp place) {
    }

    @Inject
    DataSource dataSource;

    @Inject
    RunCommandEmitter emitter;

    @Inject
    RunCancelWaker waker;

    /** Stores the cancel, then tries to send it. One that the broker does not take now is sent by {@link #sweep}. */
    public void request(String runId, String reason) {
        try (Connection c = dataSource.getConnection()) {
            record(c, runId, reason);
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
        send(runId);
    }

    /**
     * Whether this run failed only to be sent, and its work item sends it again when there is room: the wait can be long
     * when the build that it starts from is on another host. The worker that then gets it answers the cancel.
     */
    boolean isSentAgain(String runId) {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT 1 FROM factory_run r JOIN work_run_effect e ON e.run_id = r.run_id"
                        + " WHERE r.run_id = ? AND r.status = '" + FactoryRunProjection.FAILED + "' AND r.failure_cause = '"
                        + FactoryRunProjection.DISPATCH_FAILED + "' AND e.state = 'pending'")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
    }

    /** In the caller's transaction, and sent by nobody before its commit. {@link #sendSoon} is for after it. */
    public static void record(Connection c, String runId, String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(STORE)) {
            ps.setString(1, runId);
            ps.setString(2, reason);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("there is no run " + runId + " to cancel");
            }
        }
    }

    /**
     * The run is told as started: a worker has it that may not have been there when its cancel went out. It only becomes due
     * here, because the caller has the results of all the other runs to read. It goes before all that wait: this run works.
     */
    public void started(String runId) {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE run_cancel SET sent_at = NULL, next_try_at = now() - interval '1 day' WHERE run_id = ?")) {
            ps.setString(1, runId);
            if (ps.executeUpdate() == 0) {
                return; // Nobody cancelled it, as nearly always.
            }
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
        sendSoon();
    }

    /** Has the cancels that are due sent by another thread, and returns at once. */
    public void sendSoon() {
        waker.soon(this::sweep);
    }

    /**
     * Sends the stored cancel of a run. No connection is held while the broker is waited for, and a broker that does not take
     * it is no exception.
     */
    private Sent send(String runId) {
        Stored cancel = stored(runId);
        if (cancel == null) {
            return Sent.REFUSED; // The run was removed, and its cancel with it.
        }
        Sent sent = offered(new RunCommand.CancelRun(runId, cancel.reason()));
        move(cancel, sent);
        return sent;
    }

    private Sent offered(RunCommand.CancelRun cancel) {
        try {
            emitter.control(cancel);
            return Sent.TAKEN;
        } catch (RuntimeException unsent) {
            LOG.warnf(unsent, "the cancel of run %s was not sent; it is stored and is sent again", cancel.runId());
            return unsent instanceof BrokerAckFailure answer && !answer.mayHaveLanded() ? Sent.REFUSED : Sent.NOT_TAKEN;
        }
    }

    /** It ends at the first one that a broker which may be away did not take: each more would wait for the same broker. */
    @Scheduled(every = "${spire.run-cancel-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void sweep() {
        for (String runId : due()) {
            if (send(runId) == Sent.NOT_TAKEN) {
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

    private Stored stored(String runId) {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT reason, next_try_at FROM run_cancel WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Stored(runId, rs.getString(1), rs.getTimestamp(2)) : null;
            }
        } catch (SQLException failure) {
            throw failed(runId, failure);
        }
    }

    private void move(Stored cancel, Sent sent) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sent.move)) {
            ps.setString(1, cancel.runId());
            ps.setTimestamp(2, cancel.place());
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw failed(cancel.runId(), failure);
        }
    }

    private static IllegalStateException failed(String runId, SQLException failure) {
        return new IllegalStateException("the cancel of run " + runId + " could not be stored or read", failure);
    }
}
