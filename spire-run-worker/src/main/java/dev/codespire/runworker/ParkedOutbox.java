package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunPublicationParked;
import dev.codespire.runworker.WorkRunStore.Held;
import java.sql.*;
import java.util.*;
import java.util.function.Function;

/** Runtime cleanup and its outbox belong to the same spent attempt. */
record ParkedOutbox(WorkRunStore store) {
    enum Storage { RETAINED, LOST }

    /** A single commit spends the permit and queues the refusal. Even a stale observer cannot finish a parked run. */
    public boolean park(Held held) {
        var permit = held.permit().permit();
        if (!permit.reviewFix()) throw new IllegalArgumentException("Only review repairs can be parked");
        return store.update("""
                UPDATE runworker.work_run SET state='parked',parked_result=?,checkpoint_lost=false,
                    parked_sent_at=NULL,parked_checked_at=NULL,updated_at=now()
                WHERE run_id=? AND state='publishing' AND permit_id=? AND binding=? AND final_result IS NULL
                """, notification(held, true), held.execution().runId(), permit.deliveryAttemptId(),
                permit.work().publicationKey()) == 1;
    }

    private byte[] notification(Held held, boolean available) {
        var permit = held.permit().permit();
        String id = held.execution().runId();
        return store.encode(id, "parked", new dev.codespire.contract.event.RunPublicationParked(id, permit.work(), permit.deliveryAttemptId(),
                permit.head(), permit.expectedRemoteHead(), available));
    }

    /** Retry post-commit runtime cleanup after a crash. Recheck retained storage even after broker acknowledgement. */
    void check(Held snapshot, Function<Held, Storage> inspect) {
        String id = snapshot.execution().runId();
        try (Connection c = store.dataSource.getConnection()) {
            c.setAutoCommit(false);
            HeldBuildRows.lock(c, id);
            try (var ps = c.prepareStatement("""
                    SELECT * FROM runworker.work_run WHERE run_id=? AND state='parked'
                      AND permit_id=? AND published_on=? AND NOT checkpoint_lost FOR UPDATE
                    """)) {
                ps.setString(1, id);
                ps.setObject(2, snapshot.permit().permit().deliveryAttemptId());
                ps.setString(3, store.host.id());
                try (var rows = ps.executeQuery()) {
                    if (rows.next()) {
                        var current = store.read(rows);
                        if (inspect.apply(current) == Storage.RETAINED) retained(c, id);
                        else lost(c, current);
                    }
                }
            }
            c.commit();
        } catch (SQLException failure) { throw WorkRunStore.database(failure); }
    }

    private void retained(Connection c, String id) throws SQLException {
        try (var ps = c.prepareStatement("UPDATE runworker.work_run SET parked_checked_at=now() WHERE run_id=?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
    }

    private void lost(Connection c, Held held) throws SQLException {
        try (var ps = c.prepareStatement("""
                UPDATE runworker.work_run SET parked_checked_at=now(),checkpoint_lost=true,
                    parked_result=?,parked_sent_at=NULL WHERE run_id=?
                """)) {
            ps.setBytes(1, notification(held, false));
            ps.setString(2, held.execution().runId());
            ps.executeUpdate();
        }
    }

    /** A cancellation is the only terminal path out of parking. The removal remains owed across restarts. */
    public void dropParked(Held held, RunResult cancellation) {
        String id = held.execution().runId();
        store.update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',release_pending=true,updated_at=now()
                WHERE run_id=? AND state='parked' AND permit_id=? AND final_result IS NULL
                """, store.encode(id, "final", cancellation), id, held.permit().permit().deliveryAttemptId());
    }

    List<RunResult> pending() {
        List<RunResult> notices = new ArrayList<>();
        try (var c = store.dataSource.getConnection(); var ps = c.prepareStatement("""
                SELECT run_id, parked_result FROM runworker.work_run
                WHERE state='parked' AND parked_checked_at IS NOT NULL AND parked_sent_at IS NULL
                  AND (checkpoint_lost OR published_on=?) ORDER BY checkpoint_lost DESC, parked_checked_at LIMIT 20
                """)) {
            ps.setString(1, store.host.id());
            try (var rows = ps.executeQuery()) {
                while (rows.next()) notices.add(store.decode(rows.getString(1), "parked", rows.getBytes(2), RunResult.class));
            }
        } catch (SQLException failure) { throw WorkRunStore.database(failure); }
        return notices;
    }

    void acknowledge(RunPublicationParked parked) {
        store.update("""
                UPDATE runworker.work_run SET parked_sent_at=now()
                WHERE run_id=? AND state='parked' AND permit_id=? AND checkpoint_lost=?
                """, parked.runId(), parked.deliveryAttemptId(), !parked.available());
    }
}
