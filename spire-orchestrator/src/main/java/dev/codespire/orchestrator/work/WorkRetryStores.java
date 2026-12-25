package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.buildstore.BuildStoreHealth;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * A build that starts from an earlier one needs the build store that has the earlier one. While that store gives no
 * answer, Retry build is refused with its gate still open, and a build that already waits is not sent: sent anyway, a
 * retry of a first build would fail its whole item. A store that says "there is no such object" answers, so the run
 * worker still decides what is lost.
 *
 * <p>Only the run worker knows whether the disk of the earlier build is still there too, so the store is asked also when
 * the build could be read without it. The question is a network call: never ask it under the item lock.
 */
@ApplicationScoped
public class WorkRetryStores {

    /** Why Retry build was not taken. The dashboard has the words for it; a command on the ticket gets a reply. */
    static final String SILENT = "build_store_silent";

    @Inject
    DataSource dataSource;

    @Inject
    WorkItemStore store;

    @Inject
    BuildStoreHealth health;

    @Inject
    WorkStarts starts;

    private record Held(String runId, UUID storeId) {
    }

    /** Whether this answer is Retry build on an open verify gate, and the store that the retry needs is silent. */
    boolean refuses(String itemId, ResolveGate command) {
        List<EventEnvelope> history = store.history(itemId);
        return isRetry(current(history), command) && isSilent(history);
    }

    /** Whether the build of this attempt may still go, and the store that it starts from is silent. */
    boolean holdsBack(String itemId, UUID attempt) {
        List<EventEnvelope> history = store.history(itemId);
        WorkItemEvent item = current(history);
        // A stale row is not held back: the claim refuses it, which needs no store.
        return attempt.equals(item.progress().attemptId()) && "active".equals(item.workflowStatus())
                && "build".equals(item.phase()) && isSilent(history);
    }

    private static WorkItemEvent current(List<EventEnvelope> history) {
        return (WorkItemEvent) history.getLast().payload();
    }

    private static boolean isRetry(WorkItemEvent item, ResolveGate command) {
        WorkGate gate = item.gate();
        return command.approve() && !command.acceptUnverified() && gate != null && gate.refusal() == null
                && gate.id().equals(command.gateId()) && gate.version() == command.expectedVersion() && "OPEN".equals(gate.state())
                && "verify".equals(item.phase()) && WorkItemLifecycle.VERIFY_RESULT_REASONS.contains(item.reason());
    }

    private boolean isSilent(List<EventEnvelope> history) {
        return startOf(history).map(held -> !health.isAnswering(held.storeId(), held.runId())).orElse(false);
    }

    /** The earlier build that the next one starts from, when a store has it. The connection is closed before the store is asked. */
    private Optional<Held> startOf(List<EventEnvelope> history) {
        try (Connection c = dataSource.getConnection()) {
            Optional<String> run = starts.startOf(c, history);
            return run.isEmpty() ? Optional.empty() : held(c, run.orElseThrow());
        } catch (SQLException e) {
            throw WorkSourceRegistry.database(e);
        }
    }

    /** A deleted store is not asked: nothing can be read from it, and the wait would never end. */
    private static Optional<Held> held(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT s.id FROM factory_run r JOIN build_store s ON s.id = r.held_store_id"
                + " WHERE r.run_id = ? AND s.deleted_at IS NULL")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Held(runId, rs.getObject(1, UUID.class))) : Optional.empty();
            }
        }
    }
}
