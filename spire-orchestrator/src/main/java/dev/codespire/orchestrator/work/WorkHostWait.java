package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Work that waits for the host that has its build, while that host takes no work and another one does
 * (artyomsv/code-spire#680). Such a wait has an end:
 *
 * <ul>
 * <li>A check ends as {@code verify_could_not_run}, so a person sees the gate.
 * <li>A plan step that must start from the step before it asks a person too. The host may come back, so its build does not
 *     count as lost, and a Retry waits for that host again.
 * <li>Any other build starts from the base, and its prompt says so. The build that it does not start from is ended for good.
 *     The row of its hold says that, so no later build waits for it.
 * </ul>
 *
 * <p>A check with tools waits in the same way for a worker that can make its images, while that one owns no partition. When no worker
 * at work can make them, {@link WorkVerifyDispatcher#settle} has answered the check already.
 *
 * <p>The pass counts before it sends, and that can take minutes. So each wait is looked at again under the lock of its item just
 * before it ends: a host that is back meanwhile keeps its work.
 *
 * <p>With no run worker that takes builds nothing ends: the host is not the reason then, and the bell says what is. When no
 * run worker ever reported its status nobody knows the hosts. Then only work that was given back is counted.
 */
@ApplicationScoped
public class WorkHostWait {

    static final String VARIABLE = "SPIRE_FACTORY_HOST_WAIT";

    /** On the row of a build that a person is asked about. */
    static final String AWAY = "host_away";

    /** On the page of a run that was given back and is not sent again. */
    static final String NOT_STARTED = "The host that has the build it starts from took no work in time. It was not started.";

    private static final String GIVEN_BACK = " WHERE state = 'pending' AND given_back_at IS NOT NULL";

    private static final String MARKED = " SET waits_for_host_since = CASE WHEN attempt_id = ANY(?) THEN now() END"
            + " WHERE state = 'pending' AND (waits_for_host_since IS NULL) = (attempt_id = ANY(?))";

    /** One bind: the limit in seconds. The database's clock wrote the start of the wait, so it also says when it is over. */
    private static final String IS_OVER = "state = 'pending' AND waits_for_host_since <= now() - make_interval(secs => ?)";

    private static final Waiting BUILDS = new Waiting("SELECT attempt_id FROM work_run_effect" + GIVEN_BACK,
            "UPDATE work_run_effect" + MARKED,
            "SELECT attempt_id, work_item_id, run_id FROM work_run_effect WHERE " + IS_OVER,
            "SELECT start_run_id, false FROM work_run_effect WHERE attempt_id = ?");

    private static final Waiting CHECKS = new Waiting("SELECT attempt_id FROM work_verify_effect" + GIVEN_BACK,
            "UPDATE work_verify_effect" + MARKED,
            "SELECT attempt_id, work_item_id, run_id FROM work_verify_effect WHERE " + IS_OVER,
            "SELECT run_id, needs_images FROM work_verify_effect WHERE attempt_id = ?");

    private static final Logger LOG = Logger.getLogger(WorkHostWait.class);

    @Inject
    DataSource dataSource;

    @Inject
    WorkItemStore store;

    @Inject
    FactorySlots slots;

    @Inject
    WorkVerifyDeadline deadline;

    @Inject
    WorkStepTransitions steps;

    @Inject
    WorkItemTransitions transitions;

    /** Beside the slot limit, and not under spire.factory for the same reason. */
    @ConfigProperty(name = "spire.factory-host-wait")
    Duration limit;

    /**
     * The statements for one kind of work. {@code marked} has the attempts whose host is away two times, and {@code needs}
     * finds the finished build that an attempt needs, and whether the worker must make images for it.
     */
    private record Waiting(String givenBack, String marked, String over, String needs) {
    }

    private record Row(UUID attempt, String itemId, String runId) {
    }

    void check(@Observes StartupEvent event) {
        if (limit.toSeconds() < 1 || limit.getNano() != 0) {
            throw new IllegalStateException(VARIABLE + " (spire.factory-host-wait) is " + limit
                    + ". Set how long work waits for the host that has its build, in whole seconds, minutes or hours: for example 60m.");
        }
    }

    /** After the sending, so work that could go is not counted. {@code found} is what the pass saw. */
    void pass(FactoryQueueView.Found found) {
        mark(found);
        endChecks();
        each(rows(BUILDS.over(), limit.toSeconds()), this::endBuild);
        each(owed(), this::askAPerson);
    }

    /** Writes only a change: each write tells the open pages of the item. */
    private void mark(FactoryQueueView.Found found) {
        try (Connection c = dataSource.getConnection()) {
            for (Waiting kind : List.of(BUILDS, CHECKS)) {
                Object[] away = (found.usage().isGated() ? awayIn(found) : givenBackIn(c, kind.givenBack())).toArray();
                try (PreparedStatement ps = c.prepareStatement(kind.marked())) {
                    ps.setArray(1, c.createArrayOf("uuid", away));
                    ps.setArray(2, c.createArrayOf("uuid", away));
                    ps.executeUpdate();
                }
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private static List<UUID> awayIn(FactoryQueueView.Found found) {
        return found.pending().stream().filter(row -> found.usage().isAway(row.needs())).map(FactoryOrder.Pending::attemptId).toList();
    }

    private static List<UUID> givenBackIn(Connection c, String query) throws SQLException {
        List<UUID> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(query); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(rs.getObject(1, UUID.class));
            }
        }
        return rows;
    }

    /**
     * Such a check becomes one that was sent and whose time is over, and {@link WorkVerifyDeadline} answers for it as for
     * every silent one. Its own sweep does it when this worker stops in between.
     */
    private void endChecks() {
        List<Row> checks = rows(CHECKS.over(), limit.toSeconds());
        each(checks, this::endCheck);
        if (!checks.isEmpty()) {
            deadline.expire(Instant.now());
        }
    }

    private void endCheck(Row check) {
        whileStillAway(CHECKS, check, c -> {
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS); // As the database keeps it, or the end could be later than now.
            try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state = 'uncertain', reason = '" + AWAY
                    + "', sent_at = now(), expires_at = ? WHERE attempt_id = ? AND " + IS_OVER)) {
                ps.setTimestamp(1, Timestamp.from(now));
                ps.setObject(2, check.attempt());
                ps.setDouble(3, limit.toSeconds());
                if (ps.executeUpdate() == 1) {
                    LOG.warnf("check %s waited longer than %s for the host that has the build; it ends as could not run",
                            check.attempt(), VARIABLE);
                }
            }
        });
    }

    /** What ends one wait, on the connection that has the lock of its item. */
    private interface End {
        void on(Connection c) throws SQLException;
    }

    private void whileStillAway(Waiting kind, Row row, End end) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, row.itemId());
                if (isStillAway(c, kind, row)) {
                    end.on(c);
                }
            } catch (SQLException failure) {
                throw WorkSourceRegistry.database(failure);
            }
        });
    }

    /** With the counts and the place of now. While no run worker is known nobody can say that the host is back. */
    private boolean isStillAway(Connection c, Waiting kind, Row row) throws SQLException {
        FactorySlots.Usage now = slots.usage(c);
        if (!now.isGated()) {
            return true;
        }
        try (PreparedStatement ps = c.prepareStatement(kind.needs())) {
            ps.setObject(1, row.attempt());
            try (ResultSet needed = ps.executeQuery()) {
                return needed.next() && now.isAway(new SlotNeeds(WorkStarts.hostsOf(c, needed.getString(1)), needed.getBoolean(2)));
            }
        }
    }

    private void each(List<Row> rows, Consumer<Row> end) {
        for (Row row : rows) {
            try {
                end.accept(row);
            } catch (RuntimeException failure) {
                LOG.errorf(failure, "the wait of attempt %s could not be ended; the next pass tries again", row.attempt());
            }
        }
    }

    /** The ones whose item was not told yet: also after a stop between the two. */
    private List<Row> owed() {
        return rows("SELECT e.attempt_id, e.work_item_id, e.run_id FROM work_run_effect e"
                + " JOIN work_phase_attempt a ON a.id = e.attempt_id JOIN work_item w ON w.id = e.work_item_id"
                + " WHERE e.state = 'refused' AND e.reason = ? AND a.state = 'started' AND w.generation = e.generation"
                + " AND w.workflow_status = 'active' AND w.phase = 'build'", AWAY);
    }

    private List<Row> rows(String query, Object bind) {
        List<Row> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(query)) {
            ps.setObject(1, bind);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)));
                }
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return rows;
    }

    private void endBuild(Row build) {
        whileStillAway(BUILDS, build, c -> {
            WorkItemEvent item = store.load(build.itemId());
            if (WorkStepAssembly.buildsStep(item) && item.steps().chainRun().isPresent()) {
                refuse(c, build);
            } else {
                startWithoutIt(c, build);
            }
        });
    }

    private void refuse(Connection c, Row build) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_run_effect SET state = 'refused', reason = '" + AWAY
                + "' WHERE attempt_id = ? AND " + IS_OVER)) {
            ps.setObject(1, build.attempt());
            ps.setDouble(2, limit.toSeconds());
            if (ps.executeUpdate() == 0) {
                return;
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET failure_detail = ?"
                + " WHERE run_id = ? AND status = 'failed' AND failure_cause = 'DISPATCH_FAILED'")) {
            ps.setString(1, NOT_STARTED);
            ps.setString(2, build.runId());
            ps.executeUpdate();
        }
    }

    /** The next pass finds its start again, and does not find the build that is held here. */
    private void startWithoutIt(Connection c, Row build) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_run_effect SET start_known = false,"
                + " waits_for_host_since = NULL, given_back_at = NULL WHERE attempt_id = ? AND start_run_id IS NOT NULL AND "
                + IS_OVER + " RETURNING start_run_id")) {
            ps.setObject(1, build.attempt());
            ps.setDouble(2, limit.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    WorkRunHoldOutbox.holdRun(c, rs.getString(1));
                    LOG.warnf("build attempt %s waited longer than %s for the host of run %s; it starts from the base",
                            build.attempt(), VARIABLE, rs.getString(1));
                }
            }
        }
    }

    /** With verify off there is no gate to ask at, and the build ends as every failed one does. */
    private void askAPerson(Row build) {
        WorkItemTransitions.PhaseResult nothingBought = new WorkItemTransitions.PhaseResult(build.attempt(), false, 0, 0, 0, true);
        WorkItemTransitions.Outcome asked = steps.runFailed(build.itemId(),
                new WorkStepTransitions.Failure(build.runId(), RunFailureCause.RUNTIME_UNAVAILABLE.name(), nothingBought));
        WorkItemTransitions.Outcome outcome = asked != null ? asked : transitions.complete(build.itemId(), nothingBought);
        LOG.warnf("build attempt %s waited longer than %s for the host of the step before it: %s", build.attempt(), VARIABLE,
                outcome.reason());
    }
}
