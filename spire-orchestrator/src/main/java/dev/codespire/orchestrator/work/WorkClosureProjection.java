package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkExternalClosure;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Settle parked work in the decision transaction without changing past attempts or publishing anything. */
final class WorkClosureProjection {
    private WorkClosureProjection() {}

    static void apply(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_item_gate SET state='SUPERSEDED', version=version+1, channel='system', answer_key=?
                WHERE work_item_id=? AND state='OPEN'
                """)) {
            ps.setString(1, WorkExternalClosure.EXTERNAL_CLOSURE);
            ps.setString(2, item.workItemId());
            ps.executeUpdate();
        }
        try (var ps = c.prepareStatement("""
                UPDATE work_land_effect SET state='closed',reason=NULL,next_check_at=NULL,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND state='fixing'
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.executeUpdate();
        }
        WorkRunHoldOutbox.holdRunsOf(c, item.workItemId());
    }
}
