package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.WorkItemEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Called under the aggregate lock. Stop and takeover can leave both an interrupted attempt and a live worker. */
final class WorkClosureSafety {
    private WorkClosureSafety() {}

    record Check(WorkSourceRegistry.Source source, List<WorkItemEvent> facts, Map<Long, String> confirmed) {
        Check {
            facts = List.copyOf(facts);
            confirmed = Map.copyOf(confirmed);
        }
    }

    static boolean idle(Connection c, Check check) throws SQLException {
        var facts = check.facts();
        var confirmed = check.confirmed();
        var item = facts.getLast();
        if (WorkRestartClosure.pending(c, item.workItemId()) != null
                || WorkReadmission.publicationUnconfirmed(c, item) || WorkReadmission.mergeUnconfirmed(c, item))
            return false;
        if (Set.of("review", "land").contains(item.phase()) && confirmed.isEmpty()) return false;
        for (long number : confirmed.keySet()) {
            String review = ReviewIds.reviewId(check.source().repository(), number);
            WorkReviewFixRows.lock(c, review);
            if (WorkReviewFixRows.manualFixLive(c, review) || reviewing(c, item, number)) return false;
        }
        // A worker can update its run without the advisory lock. Its deferred trigger takes the item
        // row afterwards. Delivery writers take the item row before their effect.
        if (!runsEnded(c, item, confirmed)) return false;
        WorkDelivery.lockItemRow(c, item.workItemId());
        var deliveredRuns = facts.stream().map(fact -> fact.progress().execution())
                .filter(execution -> execution != null && execution.pullRequest() != null)
                .map(execution -> execution.runId()).distinct().toList();
        return effectsEnded(c, new Effects(item, confirmed, deliveredRuns));
    }

    private static boolean reviewing(Connection c, WorkItemEvent item, long number) throws SQLException {
        try (var ps = c.prepareStatement("SELECT status FROM review_status WHERE repository_id=? AND pr_id=? FOR SHARE")) {
            ps.setObject(1, item.repositoryId());
            ps.setLong(2, number);
            try (var rows = ps.executeQuery()) {
                while (rows.next()) if (WorkReviewStatusReader.UNDER_WAY.contains(rows.getString(1))) return true;
                return false;
            }
        }
    }

    private static boolean runsEnded(Connection c, WorkItemEvent item, Map<Long, String> confirmed) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT r.run_id,r.status,r.failure_cause,r.pr_number,r.pr_url,
                       EXISTS (SELECT FROM work_run_effect b WHERE b.run_id=r.run_id AND b.work_item_id=r.work_item_id
                         AND b.state='sent' AND b.ready_processed AND b.preparation_binding IS NOT NULL) AS parked
                FROM factory_run r LEFT JOIN work_phase_attempt a ON a.id=r.work_phase_attempt_id
                WHERE r.work_item_id=? AND COALESCE(a.generation,r.work_item_generation,?)=?
                ORDER BY r.run_id FOR SHARE OF r
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setLong(3, item.generation());
            try (var rows = ps.executeQuery()) {
                while (rows.next()) {
                    String status = rows.getString("status");
                    if (!Set.of("succeeded", "failed", "cancelled", "push_gate_refused", "delivered_nothing",
                            "delivered_unfinished", "awaiting_delivery").contains(status)
                            || "DISPATCH_UNCERTAIN".equals(rows.getString("failure_cause"))) return false;
                    // A ready checkpoint waits for a decision. Earlier checkpoints can already be held.
                    if ("awaiting_delivery".equals(status) && !rows.getBoolean("parked")
                            && !WorkRunHoldOutbox.isHeld(c, rows.getString("run_id")))
                        return false;
                    long number = rows.getLong("pr_number");
                    if (!rows.wasNull() && !rows.getString("pr_url").equals(confirmed.get(number))) return false;
                }
                return true;
            }
        }
    }

    // Only settled effects are safe. A stopped review retains its started observer, and Stop can
    // leave a started worker attempt whose effect has since ended. An unexplained attempt blocks.
    private static final String SETTLED = """
                WITH target AS (SELECT CAST(? AS text) AS id, CAST(? AS bigint) AS generation),
                builds AS (
                    SELECT b.attempt_id,b.run_id,b.state,b.result_processed,
                           b.ready_processed AND b.result_payload IS NULL AND b.preparation_binding IS NOT NULL AS parked
                    FROM work_run_effect b JOIN target t ON b.work_item_id=t.id AND b.generation=t.generation FOR SHARE OF b),
                drafts AS (
                    SELECT p.attempt_id,p.state FROM work_prepare_effect p
                    JOIN target t ON p.work_item_id=t.id AND p.generation=t.generation FOR SHARE OF p),
                checks AS (
                    SELECT v.attempt_id,v.state FROM work_verify_effect v
                    JOIN target t ON v.work_item_id=t.id AND v.generation=t.generation FOR SHARE OF v),
                deliveries AS (
                    SELECT d.attempt_id,d.run_id,d.state,d.reason FROM work_delivery_effect d
                    JOIN target t ON d.work_item_id=t.id AND d.generation=t.generation FOR SHARE OF d),
                lands AS (
                    SELECT l.effect_id,l.state,l.prior_merge_pending,l.merge_commit,l.pr_number FROM work_land_effect l
                    JOIN target t ON l.work_item_id=t.id AND l.generation=t.generation FOR SHARE OF l)
                SELECT 1 FROM target t WHERE
                  NOT EXISTS (SELECT FROM builds b WHERE NOT (b.state='refused' OR b.state='sent'
                    AND (b.result_processed OR b.parked)))
                  AND NOT EXISTS (SELECT FROM drafts WHERE state NOT IN ('done','refused'))
                  AND NOT EXISTS (SELECT FROM checks WHERE state NOT IN ('applied','refused'))
                  AND NOT EXISTS (SELECT FROM deliveries WHERE state NOT IN ('delivered','refused')
                    OR state='delivered' AND NOT (run_id=ANY(?)) OR reason='requested_pr_state_not_observed')
                  AND NOT EXISTS (SELECT FROM lands WHERE state NOT IN ('closed','handed','refused','fixing')
                    OR prior_merge_pending OR merge_commit IS NOT NULL OR NOT (pr_number=ANY(?)))
                  AND NOT EXISTS (SELECT FROM work_review_fix f WHERE f.work_item_id=t.id AND f.generation=t.generation
                    AND (f.state='fixing' OR NOT (f.pr_number=ANY(?))))
                  AND NOT EXISTS (SELECT FROM work_phase_attempt a WHERE a.work_item_id=t.id AND a.generation=t.generation
                    AND a.state='started' AND NOT (
                      a.phase='review' AND ?
                      OR a.phase IN ('spec','plan') AND EXISTS (SELECT FROM drafts WHERE attempt_id=a.id)
                      OR a.phase='build' AND EXISTS (SELECT FROM builds WHERE attempt_id=a.id)
                      OR a.phase='verify' AND EXISTS (SELECT FROM checks WHERE attempt_id=a.id)
                      OR a.phase='deliver' AND EXISTS (SELECT FROM deliveries WHERE attempt_id=a.id)
                      OR a.phase='land' AND EXISTS (SELECT FROM lands WHERE effect_id=a.id)))
                """;

    private record Effects(WorkItemEvent item, Map<Long, String> confirmed, List<String> deliveredRuns) {}

    private static boolean effectsEnded(Connection c, Effects effects) throws SQLException {
        var item = effects.item();
        var confirmed = effects.confirmed();
        try (var ps = c.prepareStatement(SETTLED)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setArray(3, c.createArrayOf("text", effects.deliveredRuns().toArray()));
            var numbers = c.createArrayOf("int8", confirmed.keySet().toArray(Long[]::new));
            ps.setArray(4, numbers);
            ps.setArray(5, numbers);
            ps.setBoolean(6, !confirmed.isEmpty());
            try (var rows = ps.executeQuery()) { return rows.next(); }
        }
    }
}
