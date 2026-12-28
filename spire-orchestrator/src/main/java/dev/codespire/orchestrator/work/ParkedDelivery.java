package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunPublicationParked;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.work.WorkDelivery.Effect;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

record ParkedDelivery(WorkDelivery delivery, WorkItemTransitions transitions) {
    /** A broker replay can withdraw a lost checkpoint, but never restore one or spend another permit. */
    public void parked(RunPublicationParked notice) {
        Effect seen = delivery.read(notice.deliveryAttemptId());
        if (seen == null || !seen.run().equals(notice.runId()) || !seen.item().equals(notice.work().workItemId())
                || seen.generation() != notice.work().generation()) return;
        transitions.underLock(seen.item(), (c, history, item) -> {
            Effect effect = delivery.lockDelivery(c, seen);
            if (effect == null || item.generation() != seen.generation() || !matchesPermit(c, notice)) return null;
            if ("refused".equals(effect.state())) {
                if (!notice.available()) {
                    WorkRunHoldOutbox.withdraw(c, effect);
                    lostBeforeClaim(c, history, effect);
                }
                return null;
            }
            var facts = WorkItemTransitions.facts(history);
            if (!"publishing".equals(effect.state()) || !WorkReviewFixFailure.current(item, effect)
                    || !WorkReviewFixLifecycle.inProgress(facts)) return null;
            var execution = item.progress().execution();
            var request = WorkReviewFixLifecycle.request(facts);
            UUID fix = request.progress().attemptId();
            String original = request.progress().execution().head();
            if (!notice.work().equals(execution.build()) || !notice.head().equals(execution.head())
                    || !notice.runId().equals(execution.runId())
                    || !notice.reviewedHead().equals(WorkLandFixes.lease(facts, request, original))) return null;
            try (var ps = c.prepareStatement("""
                    SELECT review_id FROM work_review_fix
                    WHERE fix_id=? AND work_item_id=? AND generation=? AND reviewed_head=? AND state='fixing'
                    """)) {
                ps.setObject(1, fix);
                ps.setString(2, effect.item());
                ps.setLong(3, effect.generation());
                ps.setString(4, original);
                try (var rows = ps.executeQuery()) {
                    if (!rows.next()) return null;
                    WorkReviewFixRows.lock(c, rows.getString(1));
                }
            }
            try (var ps = c.prepareStatement("""
                    UPDATE work_delivery_effect SET state='refused',reason='review_fix_forge_refused',
                        parked_fix_id=?,parked_available=?
                    WHERE attempt_id=? AND state='publishing'
                      AND EXISTS (SELECT 1 FROM factory_run WHERE run_id=? AND status='awaiting_delivery'
                          AND checkpoint_head=? AND ended_at IS NULL)
                      AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox WHERE run_id=?)
                    """)) {
                ps.setObject(1, fix);
                ps.setBoolean(2, notice.available());
                ps.setObject(3, effect.attempt());
                ps.setString(4, effect.run());
                ps.setString(5, notice.head());
                ps.setString(6, effect.run());
                if (ps.executeUpdate() != 1) return null;
            }
            String reason = "review_fix_forge_refused";
            WorkReviewFixRows.handed(c, fix, reason, "INTERNAL");
            var next = WorkReviewFixLifecycle.handed(item, reason, request.progress().execution());
            transitions.decide(c, new WorkItemTransitions.Decision(history, next, "delivery-parked:" + effect.attempt()));
            return null;
        });
    }

    /** A loss can cross the click. The worker sets checkpoint_lost only while the predecessor
     * is still parked, and its claim cannot pass that flag. Later attempts ignore this notice. */
    private void lostBeforeClaim(Connection c, List<dev.codespire.contract.event.EventEnvelope> history,
                                 Effect spent) throws SQLException, java.io.IOException {
        var item = (WorkItemEvent) history.getLast().payload();
        if (!WorkReviewFixLifecycle.PUSH_AGAIN.equals(item.reason()) || !"active".equals(item.workflowStatus())) return;
        var current = delivery.read(c, item.progress().attemptId(), true);
        if (current == null || !"publishing".equals(current.state()) || !current.run().equals(spent.run())) return;
        var retry = delivery.storedCommand(c, current.attempt());
        if (retry != null && spent.attempt().equals(retry.permit().parkedAttemptId()))
            delivery.stopLocked(c, history, item, current, "checkpoint_lost");
    }

    private boolean matchesPermit(Connection c, RunPublicationParked notice) throws SQLException, java.io.IOException {
        var command = delivery.storedCommand(c, notice.deliveryAttemptId());
        if (command == null) return false;
        var permit = command.permit();
        return permit.reviewFix() && notice.runId().equals(command.runId()) && notice.work().equals(permit.work())
                && notice.deliveryAttemptId().equals(permit.deliveryAttemptId()) && notice.head().equals(permit.head())
                && notice.reviewedHead().equals(permit.expectedRemoteHead());
    }

}
