package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * Which decisions tell the run worker that an item's builds are of no more use, and the row that tells it.
 * {@link WorkRunHolds} sends the row as {@code HoldWorkRun}: a build that runs is cancelled, and a build that waits at
 * its checkpoint is ended, so the run worker's retention can release its workspace.
 *
 * <p>The rule is by status: one milestone can leave an item able to go on. From {@code stopped}, {@code failed} and
 * {@code not_eligible} only a readmit moves the item, and a readmit starts a new generation whose builds have new run ids
 * and never start from an older generation's run. The exception is an item that stopped at a limit: an admin may raise its
 * limits, and it goes on with the builds it has (artyomsv/code-spire#755). {@link WorkLimitStopExpiry} ends them when
 * nobody did, and a readmit ends them at once, because nothing else would. An item that waits for an answer
 * ({@code waiting_approval}, {@code awaiting_input}, {@code capability_unavailable}) is never held: Retry build starts
 * from the build that waits.
 */
final class WorkRunHoldOutbox {
    private static final Set<String> OVER = Set.of("stopped", "failed", "not_eligible");
    /** A review fix handed over on the reviewed head leaves its fix's build unpublished (artyomsv/code-spire#623). */
    private static final Set<String> UNPUBLISHED_HAND_OFFS = Set.of("review_fix_findings_left", "review_fix_checks_left",
            "review_fix_checks_unreported", "review_fix_run_failed", "review_fix_stopped", "review_fix_conflict_left",
            "review_fix_conflict_run_failed", "review_fix_forge_refused", "review_fix_publication_failed",
            WorkReviewFixRefusal.PROTECTED_PATHS, WorkReviewFixRefusal.MERGE_MISSING);

    private WorkRunHoldOutbox() {}

    /**
     * A land fix that stopped is handed to the operator on the head it started from, so the fix's unpushed build is
     * dropped whatever status stopped it; two of those statuses are not in {@link #OVER}. A review fix handed over is too.
     */
    static boolean dropsItsBuilds(WorkItemEvent item) {
        return OVER.contains(item.workflowStatus()) && !stoppedAtLimit(item)
                || "READMITTED".equals(item.milestone())
                || "LAND_HANDED".equals(item.milestone()) && "land_fix_stopped".equals(item.reason())
                || WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone()) && UNPUBLISHED_HAND_OFFS.contains(item.reason());
    }

    /** Only the hand-off of this exact delivery can leave its build parked. Stop and readmission always revoke. */
    static void afterDecision(Connection c, WorkItemEvent item) throws SQLException {
        if ("READMITTED".equals(item.milestone())) {
            holdRunsAgainOf(c, item.workItemId());
        } else if (dropsItsBuilds(item)) {
            if (WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone())
                    && "review_fix_forge_refused".equals(item.reason())) {
                try (var ps = c.prepareStatement("SELECT 1 FROM work_delivery_effect WHERE attempt_id=? AND parked_available")) {
                    ps.setObject(1, item.progress().attemptId());
                    try (var rows = ps.executeQuery()) { if (rows.next()) return; }
                }
            }
            if (WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone()) && "review_fix_checks_left".equals(item.reason()))
                holdCheckRepairs(c, item);
            else holdRunsOf(c, item.workItemId());
        }
    }

    /** The saga projects failure before the hand-off. Only this ended build has no checkpoint to revoke. */
    private static void holdCheckRepairs(Connection c, WorkItemEvent item) throws SQLException {
        withdrawOffers(c, item.workItemId());
        String sql = HOLD_EACH_RUN + """
                 AND NOT EXISTS (SELECT FROM factory_run r
                     WHERE r.run_id=work_run_effect.run_id AND r.work_phase_attempt_id=work_run_effect.attempt_id
                       AND work_run_effect.attempt_id=? AND work_run_effect.ready_payload IS NULL AND NOT work_run_effect.ready_processed
                       AND work_run_effect.result_payload IS NOT NULL AND
                """ + WorkReviewRecheckProof.FAILED_RUN + ") ON CONFLICT DO NOTHING";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, item.workItemId());
            ps.setObject(2, item.progress().attemptId());
            ps.setString(3, WorkReviewRecheckProof.NO_CHECKPOINT);
            ps.executeUpdate();
        }
    }

    /** Losing storage after the hand-off retires only that run, even if its item has since moved on. */
    static void withdraw(Connection c, WorkDelivery.Effect effect) throws SQLException {
        withdraw(c, new Retirement(effect.item(), effect.run(), effect.attempt()));
    }

    record Retirement(String item, String run, java.util.UUID attempt) {}

    static void withdraw(Connection c, Retirement retirement) throws SQLException {
        var item = retirement.item();
        var run = retirement.run();
        var attempt = retirement.attempt();
        try (var ps = c.prepareStatement("UPDATE work_delivery_effect SET parked_available=false WHERE attempt_id=? AND parked_available")) {
            ps.setObject(1, attempt);
            if (ps.executeUpdate() == 0) return;
        }
        try (var ps = c.prepareStatement(HOLD_EACH_RUN + " AND run_id=? ON CONFLICT DO NOTHING")) {
            ps.setString(1, item);
            ps.setString(2, run);
            ps.executeUpdate();
        }
    }

    /** Whether the item waits for higher limits, so its builds are kept for a while. */
    static boolean stoppedAtLimit(WorkItemEvent item) {
        return "stopped".equals(item.workflowStatus()) && "policy_cap_reached".equals(item.reason());
    }

    private static final String INSERT = """
            INSERT INTO work_run_hold_outbox(run_id,work_item_id,generation,build_attempt_id,preparation_binding)
            SELECT run_id,work_item_id,generation,attempt_id,preparation_binding FROM work_run_effect
            WHERE preparation_binding IS NOT NULL""";

    private static final String HOLD_EACH_RUN = INSERT + " AND work_item_id=? AND run_id IS NOT NULL";

    /**
     * One row for each run of the item, once: a hold for a run that has ended changes nothing. The rule fires on every
     * event that leaves the item over, so a row that exists is left as it is.
     */
    static void holdRunsOf(Connection connection, String workItemId) throws SQLException {
        withdrawOffers(connection, workItemId);
        insert(connection, HOLD_EACH_RUN + " ON CONFLICT DO NOTHING", workItemId);
    }

    /** A delayed run association may first be visible to the result inbox after Stop. */
    static void holdLateRun(Connection connection, String run) throws SQLException {
        insert(connection, """
                INSERT INTO work_run_hold_outbox(run_id,work_item_id,generation,build_attempt_id,preparation_binding)
                SELECT e.run_id,e.work_item_id,e.generation,e.attempt_id,e.preparation_binding
                  FROM work_run_effect e JOIN work_item i ON i.id=e.work_item_id
                 WHERE e.run_id=? AND e.preparation_binding IS NOT NULL
                   AND (i.generation>e.generation OR (i.workflow_status='stopped' AND i.reason<>'policy_cap_reached'))
                ON CONFLICT DO NOTHING
                """, run);
    }

    /**
     * As {@link #holdRunsOf}, and a row that exists starts its resend window again ({@link WorkRunHolds}). For what a
     * person or the forge did to the item: a takeover, a closed ticket, a merge, a close. An operator who closes the
     * ticket of a build whose hold was missed gets it sent again.
     */
    static void holdRunsAgainOf(Connection connection, String workItemId) throws SQLException {
        holdExcept(connection, workItemId, null);
    }

    static void holdExcept(Connection connection, String workItemId, String parked) throws SQLException {
        withdrawOffers(connection, workItemId);
        try (PreparedStatement ps = connection.prepareStatement(HOLD_EACH_RUN
                + " AND run_id IS DISTINCT FROM ? ON CONFLICT (run_id) DO UPDATE SET created_at=now()")) {
            ps.setString(1, workItemId);
            ps.setString(2, parked);
            ps.executeUpdate();
        }
    }

    private static void withdrawOffers(Connection connection, String workItemId) throws SQLException {
        try (var ps = connection.prepareStatement(
                "UPDATE work_delivery_effect SET parked_available=false WHERE work_item_id=? AND parked_available")) {
            ps.setString(1, workItemId);
            ps.executeUpdate();
        }
    }

    /**
     * One build of an item that goes on: the next build does not start from it, because its host was away for too long. Without
     * this its work would stay on that host until the item ends.
     */
    static void holdRun(Connection connection, String runId) throws SQLException {
        insert(connection, INSERT + " AND run_id=? ON CONFLICT DO NOTHING", runId);
    }

    /** Whether nobody may start from this build any more. */
    static boolean isHeld(Connection connection, String runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM work_run_hold_outbox WHERE run_id=?")) {
            statement.setString(1, runId);
            try (ResultSet row = statement.executeQuery()) {
                return row.next();
            }
        }
    }

    private static void insert(Connection connection, String sql, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            statement.executeUpdate();
        }
    }
}
