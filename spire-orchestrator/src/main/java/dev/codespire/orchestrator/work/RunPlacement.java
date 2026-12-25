package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.RunTarget;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Chooses the worker of a run that does not wait for a slot: a {@code /fix} and a manual run. A free worker, or the least
 * loaded one.
 *
 * <p>It chooses under the lock of the queue, so it sees where a claim or another such run just went. A person waits for
 * this run, so the lock is tried a few times and never waited for: without it the choice may fall on a worker that another
 * run goes to at the same moment. No row is locked while it tries. A claim that meets the lock waits for the next pass.
 */
@ApplicationScoped
public class RunPlacement {

    private static final Logger LOG = Logger.getLogger(RunPlacement.class);

    private static final Duration BETWEEN_TRIES = Duration.ofMillis(50);

    @Inject
    DataSource dataSource;

    @Inject
    FactorySlots slots;

    @Inject
    WorkTopic topic;

    /** How often the lock is tried. A test tries longer. */
    int tries = 5;

    /**
     * The choice is stored before this returns, so nobody waits for the broker under the lock. Never throws: a run whose
     * worker cannot be chosen goes by its key, as before. The broker is asked first, while no transaction is open.
     */
    public RunTarget place(String runId) {
        KnownPartitions known = topic.partitions();
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            return chooseAndCommit(c, runId, known);
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "no run worker could be chosen for run %s; it goes to any of them", runId);
            return RunTarget.BY_KEY;
        }
    }

    private RunTarget chooseAndCommit(Connection c, String runId, KnownPartitions known) throws SQLException {
        try {
            tryTheQueue(c);
            RunTarget target = slots.leastLoaded(c, runId, known);
            write(c, runId, target);
            c.commit();
            return target;
        } catch (SQLException | RuntimeException failure) {
            c.rollback();
            throw failure;
        }
    }

    private void tryTheQueue(Connection c) throws SQLException {
        for (int turn = 1; turn <= tries; turn++) {
            if (slots.takesTheQueue(c)) {
                return;
            }
            if (turn < tries) {
                LockSupport.parkNanos(BETWEEN_TRIES.toNanos());
            }
        }
    }

    private static void write(Connection c, String runId, RunTarget target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET dispatched_to = ?, dispatched_partition = ? WHERE run_id = ?")) {
            ps.setString(1, target.workerId());
            ps.setObject(2, target.partition(), Types.INTEGER);
            ps.setString(3, runId);
            ps.executeUpdate();
        }
    }
}
