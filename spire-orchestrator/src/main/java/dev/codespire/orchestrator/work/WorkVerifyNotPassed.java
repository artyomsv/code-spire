package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkVerifyAcceptance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * What follows a verify that did not pass, under the item lock. Failed or unverified checks fail a step, never the item
 * (FR-F20), so a person decides at a result gate. The one exception is an item with no check commands whose profile
 * runs verify by itself: there is nothing to check and nobody asked to be asked, so it goes on, unverified
 * ({@link WorkVerifyAcceptance#skips}, ADR-046 amended 2026-12-20).
 */
@ApplicationScoped
public class WorkVerifyNotPassed {
    @Inject WorkItemTransitions transitions;
    @Inject WorkVerifyAcceptances acceptances;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;

    /**
     * @param item the item as its history holds it
     * @param next the item under the policy just observed
     */
    record NotPassed(WorkItemEvent item, WorkItemEvent next, WorkItemTransitions.PhaseResult result, WorkItemTransitions.Observation observed) {}

    WorkItemTransitions.Outcome apply(Connection c, List<EventEnvelope> history, NotPassed verified) throws SQLException, IOException {
        WorkItemEvent item = verified.item();
        WorkItemEvent next = verified.next();
        WorkItemTransitions.PhaseResult result = verified.result();
        // Eligibility first, as the passed path decides it in enter(). A tracker that cannot be read now is retried by
        // the result sweep (503); an item no longer selected, or whose verify is now off, ends not eligible. Opening the
        // gate regardless threw "Verify is off" and wedged the item with its attempt started (review of PR #184).
        String unread = verified.observed().evidence().failure();
        if (unread != null) return new WorkItemTransitions.Outcome(503, unread, item);
        WorkProgress finished = next.progress().finish(result.wallSeconds(), result.costMillicents(), result.calls()).withExecution(result.execution());
        String cause = "phase-result:" + result.attemptId();
        if (next.policy().selected() == null || "off".equals(next.policy().effective().getOrDefault(WorkPolicy.Phase.VERIFY, "off"))) {
            String reason = next.policy().selected() == null ? next.policy().reason() : "verify_off";
            WorkItemEvent ended = transitions.decide(c, new WorkItemTransitions.Decision(history,
                    WorkItemLifecycle.state(next, "not_eligible", reason, "WORK_ITEM_REFUSED", next.gate(), finished.reserve(false)), cause));
            return new WorkItemTransitions.Outcome(200, ended.reason(), ended);
        }
        WorkItemEvent checked = WorkItemLifecycle.state(next, next.workflowStatus(), next.reason(), next.milestone(), next.gate(), finished);
        if (WorkVerifyAcceptance.skips(checked)) return acceptances.goOn(c, history, new WorkVerifyAcceptances.Completed(item,
                WorkVerifyAcceptance.skip(checked, clock.now()), cause, verified.observed().artifacts().failure()));
        WorkItemEvent gated = WorkItemLifecycle.verifyResultGate(checked, item, history.size(), clock.now(), UUID.randomUUID(), result.execution().verification());
        store.appendDecision(c, history, gated, cause);
        return new WorkItemTransitions.Outcome(200, gated.reason(), gated);
    }
}
