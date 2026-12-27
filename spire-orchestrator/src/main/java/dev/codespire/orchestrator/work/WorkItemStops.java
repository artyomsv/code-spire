package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkItemStop;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Stop needs local serialization only. Never send an explicit stop through automatic fix hand-off. */
@ApplicationScoped
class WorkItemStops {
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;

    Outcome stop(WorkItemControl.LandRequest request) {
        return transitions.underLock(request.id(), (c, history, item) -> {
            if (history.size() != request.expected()) return new Outcome(409, "work_item_changed", item);
            if (Set.of("completed", "stopped").contains(item.workflowStatus()))
                return new Outcome(409, "work_item_stop_unavailable", item);
            // Only the restart that holds the pull request may finish it. A stopped item could not, and would refuse readmission too.
            if (!WorkItemStore.retired(history) && WorkRestartClosure.pending(c, request.id()) != null)
                return new Outcome(409, "restart_close_pending", item);
            WorkItemEvent stopped = WorkItemStore.retired(history) ? WorkItemStop.ordinary(item)
                    : decide(c, item, WorkItemTransitions.facts(history));
            WorkControl control = item.control() == null
                    ? new WorkControl(null, null, null, null, null, null, null, null) : item.control();
            WorkItemEvent next = stopped.controlled(control.action(request.subject(), request.note(), null));
            store.appendDecision(c, history, next, "stop-land:" + UUID.randomUUID());
            return new Outcome(200, next.reason(), next);
        });
    }

    private static WorkItemEvent decide(Connection c, WorkItemEvent item, List<WorkItemEvent> history) throws SQLException {
        if (WorkItemLifecycle.landStoppable(item)) return WorkItemLifecycle.landStopped(item);
        if (WorkReviewFixLifecycle.stoppable(item, history)) return WorkReviewFixLifecycle.stoppedByOperator(item, history);
        if ("land".equals(item.phase()) && "active".equals(item.workflowStatus())) {
            UUID attempt = item.progress().attemptId();
            if (attempt != null) WorkLandEffects.refuseBeforeMerge(c, attempt, "land_stopped_by_operator");
            return WorkItemLifecycle.stopActiveLand(item);
        }
        if (stopLandFix(c, history) || "land".equals(item.phase())) return WorkItemStop.land(item);
        return WorkItemStop.ordinary(item);
    }

    static boolean stopLandFix(Connection c, List<WorkItemEvent> history) throws SQLException {
        if (!WorkItemLifecycle.landFixInProgress(history)) return false;
        UUID fix = history.reversed().stream().filter(event -> "LAND_FIX_REQUESTED".equals(event.milestone()))
                .findFirst().orElseThrow().progress().attemptId();
        WorkLandEffects.stopFix(c, fix);
        return true;
    }
}
