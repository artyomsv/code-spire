package dev.codespire.runworker;

import dev.codespire.runworker.WorkRunStore.Held;
import java.sql.*;
import java.util.*;

final class WorkRecoveryPage {
    private volatile String cursor = "";

    List<Held> unfinished(WorkRunStore store) {
        List<Held> held = new ArrayList<>();
        try (Connection c=store.dataSource.getConnection(); PreparedStatement ps=c.prepareStatement(
                """
                SELECT * FROM runworker.work_run WHERE state='building' OR (state='publishing' AND held_by=?)
                    OR (state='parked' AND held_by=? AND NOT checkpoint_lost
                        AND (parked_checked_at IS NULL OR parked_checked_at < now() - interval '1 minute'))
                    OR (state IN ('ready','parked') AND EXISTS (SELECT 1 FROM runworker.run_claim c
                        WHERE c.run_id=work_run.run_id AND c.slot='cancel'))
                    OR (state IN ('ready','parked') AND EXISTS (SELECT 1 FROM runworker.work_publication_revocation h
                        WHERE h.run_id=work_run.run_id AND h.binding=work_run.binding))
                ORDER BY (run_id <= ?), run_id LIMIT 20
                """)) {
            ps.setString(1,store.arm());
            ps.setString(2,store.arm());
            ps.setString(3,cursor);
            try (ResultSet rows=ps.executeQuery()) {
                while(rows.next())held.add(store.read(rows));
            }
        } catch(SQLException e){throw WorkRunStore.database(e);}
        if (!held.isEmpty()) cursor = held.getLast().execution().runId();
        return List.copyOf(held);
    }

}
