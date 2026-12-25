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
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.contract.work.WorkExecution;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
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

    record Dispatch(UUID attempt, Integer index, String head, String parent, String parentHead, boolean parked) {}

    /** One read of the completed builds for this preparation. A released run can prove ancestry but cannot start work. */
    static Map<String, Dispatch> dispatches(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(DISPATCHES)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, item.preparation().binding());
            ps.setString(4, item.preparation().baseBranch());
            ps.setString(5, item.preparation().baseCommit());
            // The verified prefix commits before the bridge acknowledges its summaries.
            // Preserve those checkpoints during suspension. Dispatch still requires every acknowledgement.
            String[] committed = "suspended".equals(item.workflowStatus()) && item.steps() != null
                    ? item.steps().completed().stream().map(step -> step.execution().runId()).toArray(String[]::new)
                    : new String[0];
            ps.setArray(6, c.createArrayOf("text", committed));
            Map<String, Dispatch> runs = new HashMap<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) runs.put(rs.getString(1), new Dispatch(rs.getObject(2, UUID.class),
                        rs.getObject(3, Integer.class), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBoolean(7)));
            }
            return runs;
        }
    }

    private static final String DISPATCHES = """
            SELECT r.run_id, b.attempt_id, r.step_index, r.checkpoint_head, b.required_start_run_id, b.required_start_head,
                   r.status='awaiting_delivery' AND b.result_payload IS NULL AND r.held_in IS DISTINCT FROM 'NONE'
                   AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id=r.run_id)
                   AND NOT EXISTS (SELECT 1 FROM work_delivery_effect d WHERE d.run_id=r.run_id)
                   AND NOT EXISTS (SELECT 1 FROM work_run_effect s JOIN factory_run successor ON successor.run_id=s.run_id
                                   WHERE s.work_item_id=b.work_item_id AND s.required_start_run_id=r.run_id
                                   AND (s.ready_payload IS NOT NULL OR successor.failure_cause='CHECKPOINT_MISSING'))
            FROM factory_run r JOIN work_run_effect b ON b.run_id=r.run_id
                AND b.attempt_id=r.work_phase_attempt_id AND b.work_item_id=r.work_item_id
            JOIN work_phase_attempt a ON a.id=b.attempt_id AND a.state='completed' AND a.phase='build'
                AND a.generation=b.generation AND a.work_item_id=b.work_item_id
            WHERE r.work_item_id=? AND r.kind='BUILD' AND b.generation=? AND b.preparation_binding=?
              AND b.ready_payload IS NOT NULL AND r.base_branch=? AND r.base_commit=?
              AND (b.ready_processed OR r.run_id = ANY(?))
            FOR SHARE OF r,b
            """;

    static boolean validPrefix(WorkItemEvent item, Map<String, Dispatch> runs) {
        WorkSteps steps = item.steps();
        if (steps == null) return true;
        if (item.progress().steps() != steps.index()) return false;
        String head = item.preparation().baseCommit();
        String bundle = null;
        for (WorkSteps.StepResult step : steps.completed()) {
            WorkExecution execution = step.execution();
            Dispatch dispatch = runs.get(execution.runId());
            if (dispatch == null || !Objects.equals(dispatch.index(), step.index())
                    || !dispatch.attempt().equals(execution.build().buildAttemptId()) || !execution.head().equals(dispatch.head())
                    || !execution.build().workItemId().equals(item.workItemId()) || execution.build().generation() != item.generation()
                    || !execution.build().preparationBinding().equals(item.preparation().binding()) || execution.pullRequest() != null
                    || step.empty() != head.equals(execution.head()) || step.holdsBundle() != (bundle != null || !step.empty())
                    || !descendsFrom(runs, dispatch, bundle)) return false;
            head = execution.head();
            if (step.holdsBundle()) bundle = execution.runId();
        }
        return true;
    }

    /** A verified retry may have one or more failed builds of its own step between it and the previous step. */
    static boolean descendsFrom(Map<String, Dispatch> runs, Dispatch child, String bundle) {
        HashSet<String> visited = new HashSet<>();
        while (child.parent() != null) {
            Dispatch parent = runs.get(child.parent());
            if (!visited.add(child.parent()) || parent == null || !Objects.equals(child.parentHead(), parent.head())) return false;
            if (child.parent().equals(bundle)) return true;
            if (!Objects.equals(child.index(), parent.index())) return false;
            child = parent;
        }
        return bundle == null;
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
