package dev.codespire.runworker;

import dev.codespire.runworker.WorkRunStore.Held;
import java.sql.*;
import java.util.*;

final class WorkRecoveryPage {
    private volatile String cursor = "";

    List<Held> parkedDue(WorkRunStore store) {
        List<Held> held = new ArrayList<>();
        try (Connection c=store.dataSource.getConnection(); PreparedStatement ps=c.prepareStatement(
                """
                SELECT * FROM runworker.work_run WHERE state='parked'
                    AND ((published_on=? AND NOT checkpoint_lost AND (parked_checked_at IS NULL OR parked_checked_at < now() - interval '1 minute'))
                      OR EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=work_run.run_id AND c.slot='cancel')
                      OR EXISTS (SELECT 1 FROM runworker.work_publication_revocation h
                        WHERE h.run_id=work_run.run_id AND h.binding=work_run.binding))
                ORDER BY (run_id <= ?), run_id LIMIT 20
                """)) {
            ps.setString(1,store.host.id());
            ps.setString(2,cursor);
            try (ResultSet rows=ps.executeQuery()) {
                while(rows.next())held.add(store.read(rows));
            }
        } catch(SQLException e){throw WorkRunStore.database(e);}
        if (!held.isEmpty()) cursor = held.getLast().execution().runId();
        return List.copyOf(held);
    }

}
