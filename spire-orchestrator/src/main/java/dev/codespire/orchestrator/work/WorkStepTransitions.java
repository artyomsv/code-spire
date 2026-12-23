package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkStepLifecycle;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * The transitions of a plan step that the hard-coded phase order does not know (M4 slice 3, §6.6, A2, decision 7), as
 * {@link WorkLandTransitions} holds land's: each decision is {@link WorkStepLifecycle}'s, made under the item lock.
 */
@ApplicationScoped
public class WorkStepTransitions {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkClock clock;

    /** What a failed run of the current step bought, and the run it failed for. */
    record Failure(String runId, String cause, WorkItemTransitions.PhaseResult usage, List<RunResult.BlockedChange> blocked) {
        Failure(String runId, String cause, WorkItemTransitions.PhaseResult usage) {
            this(runId, cause, usage, List.of());
        }
    }

    /**
     * A push refusal opens its own gate even on step one. For other failures of a later step the verify gate opens on the chain
     * run's head instead of failing the item. Null when the failure is not such a step's: the ordinary completion
     * decides it then, as it decides every other build.
     */
    WorkItemTransitions.Outcome runFailed(String id, Failure failure) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                List<EventEnvelope> history = store.history(id);
                WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
                WorkItemLifecycle.EntryMode mode = WorkItemTransitions.entryMode(history);
                UUID attempt = failure.usage().attemptId();
                if (completed(c, attempt)) return new WorkItemTransitions.Outcome(200, "result_already_applied", item);
                if (!"active".equals(item.workflowStatus()) || !Objects.equals(attempt, item.progress().attemptId())) return null;
                var opening = new WorkItemLifecycle.GateOpening(history.size(), clock.now(), UUID.randomUUID());
                WorkItemEvent next;
                if (!failure.blocked().isEmpty()) {
                    if (!"build".equals(item.phase()) || !WorkStepLifecycle.asks(item, mode)) return null;
                    var refusal = new WorkGate.Refusal(attempt, failure.runId(), item.steps().index() + 1, failure.blocked());
                    next = WorkStepLifecycle.pushRefused(item, refusal, usageOf(failure.usage()), opening);
                } else {
                    if (!WorkStepLifecycle.routesRunFailure(item, mode) || verifyOff(item)) return null;
                    next = WorkStepLifecycle.stepRunFailed(item, runFailure(c, failure), opening);
                }
                next = transitions.decide(c, new WorkItemTransitions.Decision(history, next, "phase-result:" + attempt));
                return new WorkItemTransitions.Outcome(200, next.reason(), next);
            } catch (SQLException failed) {
                throw WorkSourceRegistry.database(failed);
            } catch (java.io.IOException failed) {
                throw new IllegalStateException("Cannot encode a plan step's failure", failed);
            }
        });
    }

    /**
     * Whether a plan step's ready names a start other than the one its dispatch required (A2): a head off the chain. The
     * run worker never replaces a required start, so only a crafted or crossed result differs. A build with no required
     * start may have fallen back to the base, and is not compared.
     */
    boolean offTheChain(RunResult.RunWorkReady ready) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT required_start_head FROM work_run_effect WHERE run_id=?")) {
            ps.setString(1, ready.runId());
            try (ResultSet rs = ps.executeQuery()) {
                String required = rs.next() ? rs.getString(1) : null;
                if (required == null || required.equals(ready.startFromHead())) return false;
            }
            mismatch(c, ready.runId());
            return true;
        } catch (SQLException failed) {
            throw WorkSourceRegistry.database(failed);
        }
    }

    /**
     * Whether a ready that says it committed nothing is refused (decision 14): one for an item without a plan cursor, for
     * a finished cursor, inside a land fix, at a head other than the step's start, or from a run that started from a
     * checkpoint, which always bundles its start and so holds nothing when it says it is empty (amendment 3). It fails as
     * a failed run does, so a composed item never verifies its unchanged base and an idle land fix is handed over.
     *
     * <p>Judged only while the build attempt the ready names is the current one and still open: none of these facts
     * changes then, and the completion checks the attempt again under the lock. A ready replayed after its completion
     * committed, or one whose attempt was replaced, is left to that completion, which answers it as already applied or
     * late; judged against the state its own completion left, it was refused and lost its step's summary.
     */
    boolean refusedEmpty(RunResult.RunWorkReady ready) {
        if (!ready.empty()) return false;
        List<EventEnvelope> history = store.history(ready.work().workItemId());
        if (history.isEmpty()) return false;
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        UUID attempt = ready.work().buildAttemptId();
        try (Connection c = dataSource.getConnection()) {
            if (!attempt.equals(item.progress().attemptId()) || completed(c, attempt)) return false;
            WorkItemLifecycle.EntryMode mode = WorkItemTransitions.entryMode(history);
            if (ready.startFromHead() == null && WorkStepLifecycle.acceptsEmpty(item, mode, ready.head())) return false;
            mismatch(c, ready.runId());
            return true;
        } catch (SQLException failed) {
            throw WorkSourceRegistry.database(failed);
        }
    }

    private static void mismatch(Connection c, String runId) throws SQLException {
        try (PreparedStatement note = c.prepareStatement("UPDATE work_run_effect SET reason='phase_evidence_mismatch' WHERE run_id=?")) {
            note.setString(1, runId);
            note.executeUpdate();
        }
    }

    private static WorkStepLifecycle.RunFailure runFailure(Connection c, Failure failure) throws SQLException {
        boolean missing = RunFailureCause.of(failure.cause()) == RunFailureCause.CHECKPOINT_MISSING;
        WorkItemTransitions.PhaseResult usage = failure.usage();
        return new WorkStepLifecycle.RunFailure(usage.attemptId(), missing, missing ? requiredStart(c, failure.runId()) : null,
                usageOf(usage));
    }

    private static WorkDraftLifecycle.RunUsage usageOf(WorkItemTransitions.PhaseResult usage) {
        return new WorkDraftLifecycle.RunUsage(usage.wallSeconds(), usage.costMillicents(), usage.calls(), usage.usageKnown());
    }

    /** The start the failed run was dispatched to read, which a missing checkpoint records as lost (decision 11). */
    private static String requiredStart(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT required_start_run_id FROM work_run_effect WHERE run_id=?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Replay the completed prefix against its original dispatches. Only the selected bundle must still be parked. */
    static boolean validPrefix(Connection c, WorkItemEvent item) throws SQLException {
        var steps = item.steps();
        if (steps == null) return true;
        if (item.progress().steps() != steps.index()) return false;
        String head = item.preparation().baseCommit();
        boolean bundle = false;
        for (var step : steps.completed()) {
            var execution = step.execution();
            var binding = execution.build();
            if (!binding.workItemId().equals(item.workItemId()) || binding.generation() != item.generation()
                    || !binding.preparationBinding().equals(item.preparation().binding()) || execution.pullRequest() != null
                    || step.empty() != head.equals(execution.head()) || step.holdsBundle() != (bundle || !step.empty())
                    || !dispatchMatches(c, item, execution.runId(), execution.head(), step.index(), binding.buildAttemptId()))
                return false;
            head = execution.head();
            bundle = step.holdsBundle();
        }
        return true;
    }

    /** A null attempt checks the live start. Historical dispatches can already have been released. */
    static boolean dispatchMatches(Connection c, WorkItemEvent item, String run, String head, Integer index,
                                   UUID historicalAttempt) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT b.attempt_id, r.status, b.result_payload IS NULL,
                       NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id=r.run_id),
                       NOT EXISTS (SELECT 1 FROM work_run_effect s WHERE s.required_start_run_id=r.run_id
                                   AND s.ready_payload IS NOT NULL)
                FROM factory_run r JOIN work_run_effect b ON b.run_id=r.run_id
                    AND b.attempt_id=r.work_phase_attempt_id AND b.work_item_id=r.work_item_id
                JOIN work_phase_attempt a ON a.id=b.attempt_id AND a.state='completed'
                WHERE r.run_id=? AND r.work_item_id=? AND r.kind='BUILD' AND r.checkpoint_head=?
                  AND r.step_index IS NOT DISTINCT FROM ? AND b.generation=? AND b.preparation_binding=?
                  AND b.ready_processed AND b.ready_payload IS NOT NULL
                FOR SHARE OF r,b
                """)) {
            ps.setString(1, run);
            ps.setString(2, item.workItemId());
            ps.setString(3, head);
            ps.setObject(4, index, java.sql.Types.INTEGER);
            ps.setLong(5, item.generation());
            ps.setString(6, item.preparation().binding());
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                if (historicalAttempt != null) return historicalAttempt.equals(rs.getObject(1));
                return "awaiting_delivery".equals(rs.getString(2)) && rs.getBoolean(3)
                        && rs.getBoolean(4) && rs.getBoolean(5);
            }
        }
    }

    static boolean completed(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT state FROM work_phase_attempt WHERE id=?")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && "completed".equals(rs.getString(1));
            }
        }
    }

    /** A verify switched off while the step ran has no gate to open; the ordinary completion decides the failure. */
    private static boolean verifyOff(WorkItemEvent item) {
        return item.policy().selected() == null || "off".equals(item.policy().effective().getOrDefault(WorkPolicy.Phase.VERIFY, "off"));
    }
}
