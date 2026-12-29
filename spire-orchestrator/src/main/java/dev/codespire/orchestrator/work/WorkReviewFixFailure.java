package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.PushFailure;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** A review fix whose run failed or committed nothing: its batch and its item go to the operator, for one reason. */
final class WorkReviewFixFailure {
    private WorkReviewFixFailure() {}

    /**
     * Marks the batch handed over, in the caller's transaction.
     *
     * @param charged the item with the failed run's use counted
     * @return the item at review on the execution the review held, for the caller to append
     */
    static WorkItemEvent handed(Connection c, WorkItemEvent requested, WorkItemEvent charged) throws SQLException {
        UUID fixId = requested.progress().attemptId();
        String reason = mergesTheBase(c, fixId) ? "review_fix_conflict_run_failed" : "review_fix_run_failed";
        WorkReviewFixRows.handed(c, fixId, reason, null);
        return WorkReviewFixLifecycle.handed(charged, reason, requested.progress().execution());
    }

    /** A terminal result that reaches the run bridge without a ready payload. */
    static String category(RunResult result) {
        return result instanceof RunResult.RunFailed failed && RunFailureCause.of(failed.cause()) == RunFailureCause.PUSH_REJECTED
                ? PushFailure.category(failed.detail()) : null;
    }

    record Refusal(List<EventEnvelope> history, WorkDelivery.Effect effect, String reason) {}

    /** A takeover, close or newer attempt must never be overwritten by a late refusal. */
    static boolean current(WorkItemEvent item, WorkDelivery.Effect effect) {
        return item.generation() == effect.generation() && effect.attempt().equals(item.progress().attemptId())
                && "deliver".equals(item.phase()) && "active".equals(item.workflowStatus());
    }

    /** Under the delivery item lock. Hand over directly so no false stop enters history. */
    static WorkItemEvent delivery(Connection c, Refusal refusal, FactoryRunProjection runs) throws SQLException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(refusal.history());
        WorkItemEvent item = facts.getLast();
        if ("publication_failed".equals(refusal.reason()) && WorkReviewFixLifecycle.inProgress(facts)) {
            FactoryRunProjection.RunView run = runs.find(refusal.effect().run()).orElseThrow();
            if (!"cancelled".equals(run.status()) && RunFailureCause.of(run.failureCause()) != RunFailureCause.CANCELLED) {
                return publication(c, facts, run);
            }
        }
        if (WorkReviewFixLifecycle.inProgress(facts)
                && !"publication_failed".equals(refusal.reason())) {
            var request = WorkReviewFixLifecycle.request(facts);
            String reason = "review_fix_publication_failed";
            WorkReviewFixRows.handed(c, request.progress().attemptId(), reason,
                    "checkpoint_lost".equals(refusal.reason()) ? "CHECKPOINT_MISSING" : null);
            var execution = item.progress().execution();
            return WorkReviewFixLifecycle.handed(item, reason, execution != null && WorkReviewFixRows.pushed(c, execution)
                    ? execution : request.progress().execution());
        }
        return WorkItemLifecycle.state(item, "stopped", refusal.reason(), "WORK_ITEM_REFUSED",
                item.gate(), item.progress().reserve(false));
    }

    private static WorkItemEvent publication(Connection c, List<WorkItemEvent> facts,
                                              FactoryRunProjection.RunView run) throws SQLException {
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        RunFailureCause cause = "push_gate_refused".equals(run.status()) ? RunFailureCause.GATE_REFUSED
                : RunFailureCause.of(run.failureCause());
        String reason = cause == RunFailureCause.PUSH_REJECTED
                ? "review_fix_forge_refused" : "review_fix_publication_failed";
        String note = cause == RunFailureCause.PUSH_REJECTED ? PushFailure.category(run.failureDetail()) : cause.name();
        WorkReviewFixRows.handed(c, request.progress().attemptId(), reason, note);
        return WorkReviewFixLifecycle.handed(facts.getLast(), reason, request.progress().execution());
    }

    private static boolean mergesTheBase(Connection c, UUID fixId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_review_fix WHERE fix_id=? AND base_tip IS NOT NULL")) {
            ps.setObject(1, fixId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
