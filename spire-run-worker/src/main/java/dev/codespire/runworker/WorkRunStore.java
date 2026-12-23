package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.RunUnitSpec;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Encrypted execution, topology and independently acknowledged results. Every paid or publishing claim precedes IO. */
@ApplicationScoped
public class WorkRunStore {
    @Inject DataSource dataSource;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    @Inject WorkspaceLeases leases;
    /** Only for its name: a row says which arm holds its unit, and a worker of another arm leaves that unit alone. */
    @Inject dev.codespire.runtime.RunRuntime runtime;

    public record Held(RunCommand.ExecuteWorkRun execution, RunUnitSpec unit, String unitId,
                       String state, RunResult.RunWorkReady ready, RunResult terminal,
                       RunCommand.PublishWorkRun permit, java.time.Instant updatedAt, boolean parkedChecked) {
        Held(RunCommand.ExecuteWorkRun execution, RunUnitSpec unit, String unitId, String state,
             RunResult.RunWorkReady ready, RunResult terminal, RunCommand.PublishWorkRun permit, java.time.Instant updatedAt) {
            this(execution, unit, unitId, state, ready, terminal, permit, updatedAt, false);
        }
    }

    public void revoke(RunCommand.HoldWorkRun command) {
        update("INSERT INTO runworker.work_publication_revocation(run_id,binding) VALUES (?,?) ON CONFLICT DO NOTHING",
                command.runId(),command.work().publicationKey());
    }

    public boolean revoked(RunCommand.ExecuteWorkRun command) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT 1 FROM runworker.work_publication_revocation WHERE run_id=? AND binding=?")) {
            ps.setString(1,command.runId());ps.setString(2,command.work().publicationKey());
            try(ResultSet rs=ps.executeQuery()){return rs.next();}
        }catch(SQLException failure){throw database(failure);}
    }

    /**
     * Claims a build, and the held build it starts from. When that one has another user, this build is stored finished
     * with its refusal in the same transaction: it starts nothing, now or at a redelivery, and its result is sent.
     *
     * @return claimed with the checks of the held build that must end before this build starts
     */
    HeldClaim claim(RunCommand.ExecuteWorkRun execution) {
        byte[] payload = encode(execution.runId(), "execution", execution);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            // The start the command asked for, even when the build later starts from the base: that run is retired too.
            String start = execution.execution().startFromRunId();
            if (start != null) HeldBuildRows.lock(c, start);
            if (!claimed(c, execution.runId())) { c.rollback(); return HeldClaim.REDELIVERED; }
            // Asked before this build's own row exists: it would be a successor itself.
            boolean taken = start != null && HeldBuildRows.isTaken(c, start);
            List<UUID> checks = start == null || taken ? List.of() : HeldBuildRows.owedChecks(c, start);
            insert(c, execution, payload);
            if (taken) refuse(c, execution.runId());
            c.commit();
            return taken ? HeldClaim.REFUSED : HeldClaim.claimed(checks);
        } catch (SQLException e) { throw database(e); }
    }

    private static boolean claimed(Connection c, String runId) throws SQLException {
        try (PreparedStatement claim = c.prepareStatement(
                "INSERT INTO runworker.run_claim(run_id,slot) VALUES (?,'execute') ON CONFLICT DO NOTHING")) {
            claim.setString(1, runId);
            return claim.executeUpdate() == 1;
        }
    }

    private void insert(Connection c, RunCommand.ExecuteWorkRun execution, byte[] payload) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement("""
                INSERT INTO runworker.work_run(run_id,binding,execution,state,start_from_run_id,held_by)
                VALUES (?,?,?,'building',?,?)
                """)) {
            insert.setString(1, execution.runId());
            insert.setString(2, execution.work().publicationKey());
            insert.setBytes(3, payload);
            insert.setString(4, execution.execution().startFromRunId());
            insert.setString(5, arm());
            insert.executeUpdate();
        }
    }

    private void refuse(Connection c, String runId) throws SQLException {
        try (PreparedStatement refuse = c.prepareStatement(
                "UPDATE runworker.work_run SET final_result=?,state='finished' WHERE run_id=?")) {
            refuse.setBytes(1, encode(runId, "final", HeldBuildUsers.inUse(runId)));
            refuse.setString(2, runId);
            refuse.executeUpdate();
        }
    }

    public void saveUnit(String runId, RunUnitSpec unit) {
        if (!runId.equals(unit.runId())) throw new IllegalArgumentException("The retained unit names another run");
        if (update("""
                UPDATE runworker.work_run SET unit_spec=?,updated_at=now()
                WHERE run_id=? AND state='building' AND unit_spec IS NULL
                """, encode(runId, "unit", unit), runId) != 1) {
            throw new IllegalStateException("The build topology has already been recorded or its claim is missing");
        }
    }

    public void recordUnit(String runId, String unitId) {
        update("UPDATE runworker.work_run SET unit_id=?,updated_at=now() WHERE run_id=? AND state='building'", unitId, runId);
    }

    public Optional<Held> find(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) { return row.next() ? Optional.of(read(row)) : Optional.empty(); }
        } catch (SQLException e) { throw database(e); }
    }

    public void buildResult(RunResult result) {
        if (result instanceof RunResult.RunWorkReady ready) {
            if (update("""
                    UPDATE runworker.work_run SET ready_result=?,state='ready',updated_at=now()
                    WHERE run_id=? AND binding=? AND state='building' AND unit_spec IS NOT NULL
                    """, encode(result.runId(), "ready", ready), result.runId(), ready.work().publicationKey()) != 1) {
                throw new IllegalStateException("Ready evidence does not match an unfinished retained build");
            }
        } else {
            terminal(result);
        }
    }

    /** A ready row read before revocation may since have claimed a publisher. Only observation can end that claim. */
    public void cancelReady(RunResult cancellation) {
        update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',updated_at=now()
                WHERE run_id=? AND state='ready' AND final_result IS NULL
                """, encode(cancellation.runId(), "final", cancellation), cancellation.runId());
    }

    public void terminal(RunResult result) {
        finish(result, null);
    }

    boolean finish(RunResult result, UUID attempt) {
        if (!(result instanceof RunResult.RunFinished || result instanceof RunResult.RunFailed))
            throw new IllegalArgumentException("A terminal result is required");
        return update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',release_pending=?,updated_at=now()
                WHERE run_id=? AND final_result IS NULL AND state<>'parked'
                  AND (?::uuid IS NULL OR (state='publishing' AND permit_id=?))
                """, encode(result.runId(), "final", result),
                result instanceof RunResult.RunFinished finished && finished.pushedRef()!=null
                        && !finished.agentUnobserved(), result.runId(), attempt, attempt) == 1;
    }

    /** A single commit spends the permit and queues the refusal. Even a stale observer cannot finish a parked run. */
    public boolean park(Held held) {
        var permit = held.permit().permit();
        if (!permit.reviewFix()) throw new IllegalArgumentException("Only review repairs can be parked");
        return update("""
                UPDATE runworker.work_run SET state='parked',parked_result=?,checkpoint_lost=false,
                    parked_sent_at=NULL,parked_checked_at=NULL,updated_at=now()
                WHERE run_id=? AND state='publishing' AND permit_id=? AND binding=? AND final_result IS NULL
                """, notification(held, true), held.execution().runId(), permit.deliveryAttemptId(),
                permit.work().publicationKey()) == 1;
    }

    private byte[] notification(Held held, boolean available) {
        var permit = held.permit().permit();
        String id = held.execution().runId();
        return encode(id, "parked", new RunResult.RunPublicationParked(id, permit.work(), permit.deliveryAttemptId(),
                permit.head(), permit.expectedRemoteHead(), available));
    }

    /** Retry post-commit runtime cleanup after a crash. Recheck retained storage even after broker acknowledgement. */
    public void checked(Held held, boolean available) {
        update("""
                UPDATE runworker.work_run SET parked_checked_at=now(),checkpoint_lost=NOT ?,
                    parked_result=CASE WHEN ? THEN parked_result ELSE ? END,
                    parked_sent_at=CASE WHEN ? THEN parked_sent_at ELSE NULL END
                WHERE run_id=? AND state='parked' AND permit_id=? AND NOT checkpoint_lost
                """, available, available, notification(held, false), available, held.execution().runId(),
                held.permit().permit().deliveryAttemptId());
    }

    /** A cancellation is the only terminal path out of parking. The removal remains owed across restarts. */
    public void dropParked(Held held, RunResult cancellation) {
        String id = held.execution().runId();
        update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',release_pending=true,updated_at=now()
                WHERE run_id=? AND state='parked' AND permit_id=? AND final_result IS NULL
                """, encode(id, "final", cancellation), id, held.permit().permit().deliveryAttemptId());
    }

    public List<Held> unfinished() {
        List<Held> held = new ArrayList<>();
        try (Connection c=dataSource.getConnection(); PreparedStatement ps=c.prepareStatement(
                """
                SELECT * FROM runworker.work_run WHERE state IN ('building','publishing')
                    OR (state='parked' AND held_by=? AND NOT checkpoint_lost
                        AND (parked_checked_at IS NULL OR parked_checked_at < now() - interval '1 minute'))
                    OR (state IN ('ready','parked') AND EXISTS (SELECT 1 FROM runworker.run_claim c
                        WHERE c.run_id=work_run.run_id AND c.slot='cancel'))
                    OR (state IN ('ready','parked') AND EXISTS (SELECT 1 FROM runworker.work_publication_revocation h
                        WHERE h.run_id=work_run.run_id AND h.binding=work_run.binding))
                ORDER BY COALESCE(parked_checked_at,updated_at) LIMIT 20
                """)) {
            ps.setString(1,arm());
            try (ResultSet rows=ps.executeQuery()) {
                while(rows.next())held.add(read(rows));
            }
        } catch(SQLException e){throw database(e);}
        return List.copyOf(held);
    }

    /** The owed removals of this worker's arm. */
    public List<Held> awaitingRelease() {
        List<Held> held = new ArrayList<>();
        try(Connection c=dataSource.getConnection(); PreparedStatement ps=c.prepareStatement(
                "SELECT * FROM runworker.work_run WHERE release_pending AND held_by=? ORDER BY updated_at LIMIT 20")) {
            ps.setString(1,arm());
            try(ResultSet rows=ps.executeQuery()){while(rows.next())held.add(read(rows));}
        }catch(SQLException e){throw database(e);}
        return List.copyOf(held);
    }
    /**
     * Records that nothing of a finished build is left, for a worker that found no unit to remove: only when this
     * worker's arm is the one that held it. Another arm's worker cannot see the unit, so it records nothing.
     *
     * @return whether the row was marked
     */
    public boolean releasedWhenGone(String runId) {
        return update("""
                UPDATE runworker.work_run SET release_pending=false,released_at=now()
                WHERE run_id=? AND final_result IS NOT NULL AND held_by=?
                """,runId,arm())==1;
    }
    String arm() { return runtime.type().name(); }

    /**
     * Closes a held build a retried build replaced (M4). Its result is stored for the record and marked sent, so
     * nothing reaches the orchestrator: its item already moved on to the retry. Its workspace removal is owed
     * until {@link #released} records it, so a failure or a restart in between is retried (review of PR #184, M-3).
     *
     * @return false when the row was not a ready held build any more
     */
    public boolean retire(String runId, RunResult.RunFailed result) {
        return update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',final_sent_at=now(),release_pending=true,updated_at=now()
                WHERE run_id=? AND state='ready' AND final_result IS NULL
                """, encode(runId, "final", result), runId) == 1;
    }

    /** The kept work was removed: called only after the removal returned. */
    public void released(String runId) {
        update("UPDATE runworker.work_run SET release_pending=false,released_at=now() WHERE run_id=? AND final_result IS NOT NULL",runId);
    }

    /** Only a stale/preserved owner can be replaced; the claimed publisher itself is never recreated. */
    public boolean claimPublicationRecovery(String runId, java.time.Instant staleBefore) {
        return update("""
                INSERT INTO runworker.run_lease(run_id,owner_id,heartbeat_at,unit_id)
                SELECT run_id,?,now(),unit_id FROM runworker.work_run WHERE run_id=? AND state='publishing'
                ON CONFLICT(run_id) DO UPDATE SET owner_id=EXCLUDED.owner_id,heartbeat_at=now(),
                    unit_id=EXCLUDED.unit_id,preserved_at=NULL
                WHERE runworker.run_lease.preserved_at IS NOT NULL OR runworker.run_lease.heartbeat_at < ?
                """, leases.ownerId(),runId,Timestamp.from(staleBefore))==1;
    }

    public void abandonBuild(RunResult.RunFailed failure) {
        update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',updated_at=now()
                WHERE run_id=? AND state='building'
                """,encode(failure.runId(),"final",failure),failure.runId());
    }

    public List<RunResult> pendingResults() {
        List<RunResult> results = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT run_id,ready_result,final_result,ready_sent_at,final_sent_at,parked_result,parked_sent_at,parked_checked_at,state FROM runworker.work_run
                WHERE (ready_result IS NOT NULL AND ready_sent_at IS NULL)
                   OR (final_result IS NOT NULL AND final_sent_at IS NULL)
                   OR (state='parked' AND parked_checked_at IS NOT NULL AND parked_sent_at IS NULL)
                ORDER BY updated_at LIMIT 20
                """); ResultSet rows = ps.executeQuery()) {
            while (rows.next()) {
                String id = rows.getString("run_id");
                if (rows.getTimestamp("ready_sent_at") == null && rows.getBytes("ready_result") != null)
                    results.add(decode(id, "ready", rows.getBytes("ready_result"), RunResult.class));
                if ("parked".equals(rows.getString("state")) && rows.getTimestamp("parked_checked_at") != null
                        && rows.getTimestamp("parked_sent_at") == null)
                    results.add(decode(id, "parked", rows.getBytes("parked_result"), RunResult.class));
                if (rows.getTimestamp("final_sent_at") == null && rows.getBytes("final_result") != null)
                    results.add(decode(id, "final", rows.getBytes("final_result"), RunResult.class));
            }
        } catch (SQLException e) { throw database(e); }
        return List.copyOf(results);
    }

    public void acknowledged(RunResult result) {
        if (result instanceof RunResult.RunPublicationParked parked) {
            update("""
                    UPDATE runworker.work_run SET parked_sent_at=now()
                    WHERE run_id=? AND state='parked' AND permit_id=? AND checkpoint_lost=?
                    """, parked.runId(), parked.deliveryAttemptId(), !parked.available());
            return;
        }
        if (result instanceof RunResult.RunWorkReady) {
            update("UPDATE runworker.work_run SET ready_sent_at=now() WHERE run_id=? AND ready_result IS NOT NULL", result.runId());
        } else {
            update("UPDATE runworker.work_run SET final_sent_at=now() WHERE run_id=? AND final_result IS NOT NULL", result.runId());
        }
    }

    Held read(ResultSet row) throws SQLException {
        String id = row.getString("run_id");
        return new Held(decode(id, "execution", row.getBytes("execution"), RunCommand.ExecuteWorkRun.class),
                decode(id, "unit", row.getBytes("unit_spec"), RunUnitSpec.class), row.getString("unit_id"), row.getString("state"),
                decode(id, "ready", row.getBytes("ready_result"), RunResult.RunWorkReady.class),
                decode(id, "final", row.getBytes("final_result"), RunResult.class),
                decode(id, "permit", row.getBytes("permit"), RunCommand.PublishWorkRun.class),row.getTimestamp("updated_at").toInstant(),
                row.getTimestamp("parked_checked_at") != null);
    }

    byte[] encode(String id, String slot, Object value) {
        try { return encryption.encrypt(mapper.writeValueAsBytes(value), "held-work:" + id + ":" + slot); }
        catch (java.io.IOException e) { throw new IllegalStateException("Cannot encode retained work", e); }
    }

    private <T> T decode(String id, String slot, byte[] value, Class<T> type) {
        if (value == null) return null;
        try { return mapper.readValue(encryption.decrypt(value, "held-work:" + id + ":" + slot), type); }
        catch (java.io.IOException e) { throw new IllegalStateException("Cannot decode retained work", e); }
    }

    private int update(String sql, Object... args) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i=0;i<args.length;i++) ps.setObject(i+1,args[i]);
            return ps.executeUpdate();
        } catch (SQLException e) { throw database(e); }
    }

    private static IllegalStateException database(SQLException e) {
        return new IllegalStateException("Retained work could not be recorded", e);
    }
}
