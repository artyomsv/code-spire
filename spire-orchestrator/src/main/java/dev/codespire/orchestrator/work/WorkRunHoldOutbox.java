package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Set;

/**
 * Which decisions tell the run worker that an item's builds are of no more use, and the row that tells it.
 * {@link WorkRunHolds} sends the row as {@code HoldWorkRun}: a build that runs is cancelled, and a build that waits at
 * its checkpoint is ended, so the run worker's retention can release its workspace.
 *
 * <p>The rule is by status, not by milestone: one milestone can leave an item able to go on. From {@code stopped},
 * {@code failed} and {@code not_eligible} only a readmit moves the item, and a readmit starts a new generation whose
 * builds have new run ids and never start from an older generation's run. An item that waits for an answer
 * ({@code waiting_approval}, {@code awaiting_input}, {@code capability_unavailable}) is never held: Retry build starts
 * from the build that waits.
 */
final class WorkRunHoldOutbox {
    private static final Set<String> OVER = Set.of("stopped", "failed", "not_eligible");

    private WorkRunHoldOutbox() {}

    /**
     * A land fix that stopped is handed to the operator on the head it started from, so the fix's unpushed build is
     * dropped whatever status stopped it; two of those statuses are not in {@link #OVER}.
     */
    static boolean dropsItsBuilds(WorkItemEvent item) {
        return OVER.contains(item.workflowStatus())
                || "LAND_HANDED".equals(item.milestone()) && "land_fix_stopped".equals(item.reason());
    }

    /** One row for each run of the item, once: a hold for a run that has ended changes nothing. */
    static void holdRunsOf(Connection connection, String workItemId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO work_run_hold_outbox(run_id,work_item_id,generation,build_attempt_id,preparation_binding)
                SELECT run_id,work_item_id,generation,attempt_id,preparation_binding FROM work_run_effect
                WHERE work_item_id=? AND run_id IS NOT NULL AND preparation_binding IS NOT NULL ON CONFLICT DO NOTHING
                """)) {
            statement.setString(1, workItemId);
            statement.executeUpdate();
        }
    }
}
