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
    /** A row says which host holds its unit, and a worker of another one leaves that unit alone. */
    @Inject RunHost host;
    @Inject HeldObjects objects;

    /** @param publishedOn the host that claimed the last permit; null when none did, or an older worker */
    public record Held(RunCommand.ExecuteWorkRun execution, RunUnitSpec unit, String unitId,
                       String state, RunResult.RunWorkReady ready, RunResult terminal,
<<<<<<< HEAD
                       RunCommand.PublishWorkRun permit, java.time.Instant updatedAt, boolean parkedChecked) {
        Held(RunCommand.ExecuteWorkRun execution, RunUnitSpec unit, String unitId, String state,
             RunResult.RunWorkReady ready, RunResult terminal, RunCommand.PublishWorkRun permit, java.time.Instant updatedAt) {
            this(execution, unit, unitId, state, ready, terminal, permit, updatedAt, false);
=======
                       RunCommand.PublishWorkRun permit, java.time.Instant updatedAt, String publishedOn) {
        /** A row that names no host of a publication. */
        public Held(RunCommand.ExecuteWorkRun execution, RunUnitSpec unit, String unitId, String state,
                    RunResult.RunWorkReady ready, RunResult terminal, RunCommand.PublishWorkRun permit,
                    java.time.Instant updatedAt) {
            this(execution, unit, unitId, state, ready, terminal, permit, updatedAt, null);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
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
        byte[] payload = encode(execution.runId(), "execution", execution.withoutStores());
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            // The start the command asked for, even when the build later starts from the base: that run is retired too.
            String start = execution.execution().startFromRunId();
            if (start != null) HeldBuildRows.lockForUse(c, host, start);
            if (!claimed(c, execution.runId())) { c.rollback(); return HeldClaim.REDELIVERED; }
            // Asked before this build's own row exists: it would be a successor itself.
            boolean taken = start != null && HeldBuildRows.isTaken(c, start);
            List<UUID> checks = start == null || taken ? List.of() : HeldBuildRows.owedChecks(c, host, start);
            insert(c, execution, payload);
            if (taken) refuse(c, execution.runId());
            else if (execution.store() != null) objects.assign(c, execution);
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
                INSERT INTO runworker.work_run(run_id,binding,execution,state,start_from_run_id,held_by,held_on)
                VALUES (?,?,?,'building',?,?,?)
                """)) {
            insert.setString(1, execution.runId());
            insert.setString(2, execution.work().publicationKey());
            insert.setBytes(3, payload);
            insert.setString(4, execution.execution().startFromRunId());
            insert.setString(5, host.arm());
            insert.setString(6, host.id());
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

<<<<<<< HEAD
    public void terminal(RunResult result) {
        finish(result, null);
=======
    /** What a recovery may settle. Another arm can say nothing about a publication, and another host only that it is lost. */
    public List<Held> unfinished(java.time.Instant staleBefore) {
        List<Held> held = new ArrayList<>();
        try (Connection c=dataSource.getConnection(); PreparedStatement ps=UnfinishedRows.unfinished(c, this, staleBefore)) {
            try(ResultSet rows=ps.executeQuery()){while(rows.next())held.add(read(rows));}
        } catch(SQLException e){throw database(e);}
        return List.copyOf(held);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

<<<<<<< HEAD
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

    public boolean park(Held held) { return new ParkedOutbox(this).park(held); }
    public void dropParked(Held held, RunResult result) { new ParkedOutbox(this).dropParked(held, result); }
    void inspect(Held held, java.util.function.Function<Held, ParkedOutbox.Storage> check) {
        new ParkedOutbox(this).check(held, check);
    }

    private final WorkRecoveryPage recovery = new WorkRecoveryPage();
    public List<Held> unfinished() { return recovery.unfinished(this); }

    /** The owed removals of this worker's arm. */
=======
    /** The owed removals that this worker can do or may record ({@link HeldHosts#MAY_BE_RECORDED_GONE}). */
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    public List<Held> awaitingRelease() {
        List<Held> held = new ArrayList<>();
        try(Connection c=dataSource.getConnection(); PreparedStatement ps=c.prepareStatement(
                "SELECT * FROM runworker.work_run WHERE release_pending AND "+HeldHosts.MAY_BE_RECORDED_GONE+" ORDER BY updated_at LIMIT 20")) {
            ps.setString(1,host.id());ps.setString(2,host.armOfDropped());
            try(ResultSet rows=ps.executeQuery()){while(rows.next())held.add(read(rows));}
        }catch(SQLException e){throw database(e);}
        return List.copyOf(held);
    }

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

    /** Call it before the removal, or {@link #released} records nothing for a row of an older worker. */
    void nameBeforeRemoval(UnnamedBuild build) { build.name(dataSource, host); }

    /**
     * Records that nothing of a finished build is left: called only after its removal returned, or when no unit was found.
     * Only for a build of this worker's host, or one whose disk was dropped. A worker of another host finds nothing in
     * either case, so it records nothing.
     *
     * @return whether the row was marked; when not, its lease stays too
     */
    public boolean released(String runId) {
        return update("UPDATE runworker.work_run SET release_pending=false,released_at=now() WHERE run_id=? AND final_result IS NOT NULL AND "
                +HeldHosts.MAY_BE_RECORDED_GONE,runId,host.id(),host.armOfDropped())==1;
    }

    /**
     * Only a stale/preserved owner can be replaced; the claimed publisher itself is never recreated. Under the build's
     * lock, like the claim of a permit, so it cannot begin while a watchdog stops the build. The rule of the list is asked again.
     */
    public boolean claimPublicationRecovery(String runId, java.time.Instant staleBefore) {
        try {
            return BuildTransaction.under(dataSource, c -> HeldBuildRows.lockForUse(c, host, runId), c ->
                    UnfinishedRows.maySettle(c, this, runId, staleBefore) && changed(c, """
                    INSERT INTO runworker.run_lease(run_id,owner_id,heartbeat_at,unit_id)
                    SELECT run_id,?,now(),unit_id FROM runworker.work_run WHERE run_id=? AND state='publishing'
                    ON CONFLICT(run_id) DO UPDATE SET owner_id=EXCLUDED.owner_id,heartbeat_at=now(),
                        unit_id=EXCLUDED.unit_id,preserved_at=NULL
                    WHERE runworker.run_lease.preserved_at IS NOT NULL OR runworker.run_lease.heartbeat_at < ?
                    """, leases.ownerId(),runId,Timestamp.from(staleBefore))==1 && UnfinishedRows.namesThePublisher(c,host,runId));
        } catch (SQLException e) { throw database(e); }
    }

    /** @param stop runs only when the build is unfinished and {@link HeldBuildRows#MAY_BE_ABANDONED}; when it throws, the build stays as it was. A row that another worker is stopping is left to a later pass. */
    public boolean abandonBuild(RunResult.RunFailed failure, java.time.Instant staleBefore, Runnable stop) {
        byte[] result = encode(failure.runId(), "final", failure);
        try {
            return BuildTransaction.under(dataSource, c -> { }, c -> {
                if (changed(c, "UPDATE runworker.work_run SET final_result=?,state='finished',updated_at=now() WHERE run_id=?"
                        + " AND state='building' AND " + HeldBuildRows.MAY_BE_ABANDONED, result, failure.runId(),
                        Timestamp.from(staleBefore), host.id(), Timestamp.from(staleBefore), Timestamp.from(staleBefore)) != 1) return false;
                stop.run();
                return true;
            });
        } catch (SQLException e) { throw database(e); }
    }

    public List<RunResult> pendingResults() { return pendingResults(UnsentRows.SOME); }

    List<RunResult> pendingResults(UnsentRows chosen) {
        List<RunResult> results = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = chosen.prepared(c,
                "SELECT run_id,ready_result,final_result,ready_sent_at,final_sent_at FROM runworker.work_run WHERE "
                        + HeldBuildRows.UNSENT); ResultSet rows = ps.executeQuery()) {
            while (rows.next()) {
                String id = rows.getString("run_id");
                if (rows.getTimestamp("ready_sent_at") == null && rows.getBytes("ready_result") != null)
                    results.add(decode(id, "ready", rows.getBytes("ready_result"), RunResult.class));
                if (rows.getTimestamp("final_sent_at") == null && rows.getBytes("final_result") != null)
                    results.add(decode(id, "final", rows.getBytes("final_result"), RunResult.class));
            }
        } catch (SQLException e) { throw database(e); }
        return List.copyOf(results);
    }

<<<<<<< HEAD
    List<RunResult> pendingParked() {
        return new ParkedOutbox(this).pending();
=======
    boolean isUnsent(String runId) {
        try (Connection c = dataSource.getConnection()) { return HeldBuildRows.isUnsent(c, runId, leases.ownerId()); } catch (SQLException e) { throw database(e); }
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    public void acknowledged(RunResult result) {
        if (result instanceof dev.codespire.contract.event.RunPublicationParked parked) {
            new ParkedOutbox(this).acknowledge(parked);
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
<<<<<<< HEAD
                row.getTimestamp("parked_checked_at") != null);
=======
                row.getString("published_on"));
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    byte[] encode(String id, String slot, Object value) {
        try { return encryption.encrypt(mapper.writeValueAsBytes(value), "held-work:" + id + ":" + slot); }
        catch (java.io.IOException e) { throw new IllegalStateException("Cannot encode retained work", e); }
    }

    <T> T decode(String id, String slot, byte[] value, Class<T> type) {
        if (value == null) return null;
        try { return mapper.readValue(encryption.decrypt(value, "held-work:" + id + ":" + slot), type); }
        catch (java.io.IOException e) { throw new IllegalStateException("Cannot decode retained work", e); }
    }

<<<<<<< HEAD
    int update(String sql, Object... args) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
=======
    private int update(String sql, Object... args) {
        try (Connection c = dataSource.getConnection()) { return changed(c, sql, args); }
        catch (SQLException e) { throw database(e); }
    }

    private static int changed(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
            for (int i=0;i<args.length;i++) ps.setObject(i+1,args[i]);
            return ps.executeUpdate();
        }
    }

    static IllegalStateException database(SQLException e) {
        return new IllegalStateException("Retained work could not be recorded", e);
    }
}
