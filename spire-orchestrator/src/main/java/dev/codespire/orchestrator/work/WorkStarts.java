package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkSteps;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * From which finished build a build starts, asked before it is sent: the queue must know which hosts can read that build. It
 * reads the database only.
 */
@ApplicationScoped
public class WorkStarts {

    private static final Logger LOG = Logger.getLogger(WorkStarts.class);

    @Inject
    DataSource dataSource;

    @Inject
    WorkItemStore store;

    @Inject
    WorkStepAssembly steps;

    @Inject
    WorkVerifyHistory verifyHistory;

    private record Waiting(UUID attempt, String itemId) {
    }

    /**
     * Writes the start of each waiting build that has none yet. The attempt of a row never changes, so once is enough. One
     * row that fails must not hold back the others; its claim looks for itself.
     */
    void fill() {
        for (Waiting row : unknown()) {
            try {
                fill(row);
            } catch (RuntimeException failure) {
                LOG.errorf(failure, "the start of the build of attempt %s is not known; the next pass tries again", row.attempt());
            }
        }
    }

    private List<Waiting> unknown() {
        List<Waiting> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT attempt_id, work_item_id FROM work_run_effect"
                     + " WHERE state = 'pending' AND NOT start_known ORDER BY created_at");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Waiting(rs.getObject(1, UUID.class), rs.getString(2)));
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return rows;
    }

    private void fill(Waiting row) {
        List<EventEnvelope> history = store.history(row.itemId());
        WorkItemEvent item = current(history);
        // A stale row has no start: its claim refuses it, on any host.
        boolean isCurrent = item.progress() != null && row.attempt().equals(item.progress().attemptId());
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE work_run_effect SET start_run_id = ?, start_known = true WHERE attempt_id = ?")) {
            ps.setString(1, isCurrent ? startOf(c, history).orElse(null) : null);
            ps.setObject(2, row.attempt());
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private static WorkItemEvent current(List<EventEnvelope> history) {
        return (WorkItemEvent) history.getLast().payload();
    }

    /** The hosts that can read the build which the next one starts from; null when any host will do, or nobody said it. */
    String placeOf(Connection c, List<EventEnvelope> history) throws SQLException {
        Optional<String> start;
        try {
            start = startOf(c, history);
        } catch (IllegalStateException unreadable) {
            return null; // The assembly meets the same fault after this and stops the item with its reason.
        }
        return start.isEmpty() ? null : hostsOf(c, start.orElseThrow());
    }

    /**
     * The hosts that can read this finished build, as it is known now; null when nobody said it. A claim asks for it under the
     * lock of the item: a run worker can correct the place after the pass read it.
     */
    static String hostsOf(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT held_host FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The earlier build that the next one of this item starts from: the same choice as {@code WorkRunAssembly.assemble} makes
     * under the lock. Empty when it starts from the base.
     */
    Optional<String> startOf(Connection c, List<EventEnvelope> history) throws SQLException {
        // A land fix and a review fix clone the branch of the pull request, also when they are retried.
        if (WorkItemTransitions.entryMode(history).fixesPullRequest()) {
            return Optional.empty();
        }
        WorkItemEvent item = current(history);
        if (!WorkStepAssembly.buildsStep(item)) {
            return verifyHistory.lastNotPassed(c, item.workItemId(), item.generation())
                    .filter(previous -> verifyHistory.canStartFrom(c, previous))
                    .map(WorkVerifyHistory.Previous::runId);
        }
        if (item.gate() != null && item.gate().refusal() != null) { // A retry after a refused push starts where the step did.
            return item.steps().chainRun().map(WorkSteps.StepResult::execution).map(execution -> execution.runId());
        }
        return steps.start(c, item).map(WorkStepAssembly.Start::fromRunId);
    }
}
