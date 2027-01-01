package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.RuntimeType;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The verify claim and its result outbox (M4). The claim shares {@code runworker.run_claim} with builds, under
 * the slot {@code verify:<attempt>} beside the build's own {@code execute} slot, so a redelivered command runs
 * no second verify. Payloads are encrypted: a result's tails can quote source.
 *
 * <p>A running check names the worker that runs it (artyomsv/code-spire#677). Its row is ended by that worker, or by one
 * that took the row over because the owner is silent.
 */
@ApplicationScoped
public class WorkVerifyStore {
    @Inject DataSource dataSource;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    /** Its id names this worker, and its heartbeat keeps this worker's checks alive. */
    @Inject WorkspaceLeases leases;
    @Inject RunHost host;
    @ConfigProperty(name = "spire.run.orphan-stale-after-seconds") long staleAfterSeconds;

    static String slot(UUID attempt) {
        return "verify:" + attempt;
    }

    /**
     * Claims a check of a held build. A refused one is stored finished and cleaned in the same transaction: it made
     * nothing, so nobody waits for it, and a redelivery starts nothing.
     *
     * @return claimed with the older checks of the same build that must end first
     */
    HeldClaim claim(RunCommand.VerifyWork command) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            HeldBuildRows.lockForUse(c, host, command.runId());
            if (!claimed(c, command)) { c.rollback(); return HeldClaim.REDELIVERED; }
            List<UUID> older = HeldBuildRows.owedChecks(c, host, command.runId());
            boolean mayRun = HeldBuildRows.mayBeChecked(c, command.runId());
            if (mayRun) insertRunning(c, command);
            else insertRefused(c, command);
            c.commit();
            return mayRun ? HeldClaim.claimed(older) : HeldClaim.REFUSED;
        } catch (SQLException failure) { throw database(failure); }
    }

    private static boolean claimed(Connection c, RunCommand.VerifyWork command) throws SQLException {
        try (PreparedStatement claim = c.prepareStatement(
                "INSERT INTO runworker.run_claim(run_id,slot) VALUES (?,?) ON CONFLICT DO NOTHING")) {
            claim.setString(1, command.runId());
            claim.setString(2, slot(command.attemptId()));
            return claim.executeUpdate() == 1;
        }
    }

    /** The keys of a store and the login of a registry end with the message that brought them. */
    private static RunCommand.VerifyWork withoutLogins(RunCommand.VerifyWork command) {
        return command.withStore(null).withRegistry(null);
    }

    private void insertRunning(Connection c, RunCommand.VerifyWork command) throws SQLException {
        // Not now(): that is when this transaction began, and the wait for the lock after it has no limit.
        try (PreparedStatement insert = c.prepareStatement("""
                INSERT INTO runworker.work_verify(attempt_id,run_id,command,state,owner_id,owner_seen_at,ran_on)
                VALUES (?,?,?,'running',?,clock_timestamp(),?)
                """)) {
            insert.setObject(1, command.attemptId());
            insert.setString(2, command.runId());
            insert.setBytes(3, encode(command.attemptId(), "command", withoutLogins(command)));
            insert.setString(4, leases.ownerId());
            insert.setString(5, host.id());
            insert.executeUpdate();
        }
        GuestRows.expect(c, host, command.runId());
    }

    private void insertRefused(Connection c, RunCommand.VerifyWork command) throws SQLException {
        RunVerification.RunWorkVerified result = new RunVerification.RunWorkVerified(command.runId(), command.work(),
                VerifyOutcomes.refused(command));
        try (PreparedStatement insert = c.prepareStatement("""
                INSERT INTO runworker.work_verify(attempt_id,run_id,command,state,result,cleaned_at)
                VALUES (?,?,?,'finished',?,now())
                """)) {
            insert.setObject(1, command.attemptId());
            insert.setString(2, command.runId());
            insert.setBytes(3, encode(command.attemptId(), "command", withoutLogins(command)));
            insert.setBytes(4, encode(command.attemptId(), "result", result));
            insert.executeUpdate();
        }
    }

    /** @return false when the check is not this worker's any more: somebody else reports it, and this result is dropped */
    public boolean finish(RunVerification.RunWorkVerified result) {
        UUID attempt = result.verification().attemptId();
        return update("UPDATE runworker.work_verify SET state='finished',result=?,updated_at=now() WHERE attempt_id=? AND state='running' AND owner_id=?",
                encode(attempt, "result", result), attempt, leases.ownerId()) == 1;
    }

    public List<RunVerification.RunWorkVerified> unsent() {
        List<RunVerification.RunWorkVerified> results = new ArrayList<>();
        for (Row row : rows("SELECT attempt_id,result FROM runworker.work_verify WHERE state='finished' AND sent_at IS NULL ORDER BY random() LIMIT 20"))
            results.add(decode(row.attempt(), "result", row.payload(), RunVerification.RunWorkVerified.class));
        return List.copyOf(results);
    }

    public void sent(UUID attempt) {
        update("UPDATE runworker.work_verify SET sent_at=now() WHERE attempt_id=? AND sent_at IS NULL", attempt);
    }

    /**
     * The running checks that this worker may end: its own, and those of its host whose owner is silent. Only a worker of the
     * host that ran a check can remove its containers. A silent row that names no host is left to a worker of the arm that
     * holds the build. The own ones are listed whatever the arm: while this worker lives no other one may end them, and here
     * they made nothing.
     *
     * @param arm the arm of this worker
     * @param inHand the checks that this worker runs now. They are left out here, or they could be all that one list holds
     */
    public List<RunCommand.VerifyWork> endable(RuntimeType arm, Set<UUID> inHand) {
        return commands(rows("SELECT attempt_id,command FROM runworker.work_verify WHERE state='running' AND (owner_id=? OR ("
                + HeldBuildRows.OWNER_IS_SILENT + " AND COALESCE(ran_on=?," + HeldBuildRows.CHECKED_BUILD_HELD_BY + "=?,true)))"
                + " AND NOT (attempt_id = ANY(?::uuid[])) ORDER BY created_at LIMIT 20",
                leases.ownerId(), (double) staleAfterSeconds, host.id(), arm.name(), arrayOf(inHand)));
    }

    /**
     * The running checks that nobody ended for {@link HeldBuildRows#NOBODY_ENDS_IT} stale times: what is left to a worker
     * with the build lane off. The watchdog finds a build by its unit, and a build that only a store has can have none. A
     * check that was given up counts at once ({@link #giveUp}). A check of another host is left to that host.
     *
     * @param arm the arm of this worker, for a row that names no host. The check of a build that no arm holds is then left to
     *            a worker with the lane on
     */
    List<RunCommand.VerifyWork> leftByAll(RuntimeType arm, Set<UUID> inHand) {
        return commands(rows("SELECT attempt_id,command FROM runworker.work_verify WHERE state='running' AND "
                + HeldBuildRows.OWNER_IS_SILENT + " AND COALESCE(ran_on=?," + HeldBuildRows.CHECKED_BUILD_HELD_BY + "=?)"
                + " AND NOT (attempt_id = ANY(?::uuid[])) ORDER BY created_at LIMIT 20",
                (double) staleAfterSeconds * HeldBuildRows.NOBODY_ENDS_IT, host.id(), arm.name(), arrayOf(inHand)));
    }

    private List<RunCommand.VerifyWork> commands(List<Row> rows) {
        return rows.stream().map(row -> decode(row.attempt(), "command", row.payload(), RunCommand.VerifyWork.class)).toList();
    }

    /**
     * Makes this worker the owner of a check that {@link #endable} or {@link #leftByAll} listed.
     *
     * @return false when another worker took it first, or its owner lives after all
     */
    public boolean takeOver(UUID attempt) {
        return update("UPDATE runworker.work_verify SET owner_id=?,owner_seen_at=now() WHERE attempt_id=? AND state='running' AND (owner_id=? OR "
                + HeldBuildRows.OWNER_IS_SILENT + ")", leases.ownerId(), attempt, leases.ownerId(), (double) staleAfterSeconds) == 1;
    }

    /** Whether the check still runs for this worker. A failed read throws: it is no licence to go on. */
    public boolean isMine(UUID attempt) {
        return isRow("SELECT 1 FROM runworker.work_verify WHERE attempt_id=? AND state='running' AND owner_id=?", attempt);
    }

    /** Whether this worker still has something to say about the check: its result is not sent, or it has none yet. */
    boolean isOpen(UUID attempt) {
        return isRow("SELECT 1 FROM runworker.work_verify WHERE attempt_id=?"
                + " AND (state='finished' AND sent_at IS NULL OR state='running' AND owner_id=?)", attempt);
    }

    private boolean isRow(String sql, UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, attempt);
            ps.setString(2, leases.ownerId());
            try (ResultSet row = ps.executeQuery()) { return row.next(); }
        } catch (SQLException failure) { throw database(failure); }
    }

    /** This worker stops and leaves the check as it is: the next pass of a worker that may end it does so at once. */
    public void giveUp(UUID attempt) {
        update("UPDATE runworker.work_verify SET owner_id=NULL,owner_seen_at='-infinity' WHERE attempt_id=? AND state='running' AND owner_id=?",
                attempt, leases.ownerId());
    }

    private static String arrayOf(Set<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    private record Row(UUID attempt, byte[] payload) {}

    private List<Row> rows(String sql, Object... args) {
        List<Row> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(new Row(rs.getObject(1, UUID.class), rs.getBytes(2)));
            }
        } catch (SQLException failure) { throw database(failure); }
        return rows;
    }

    private byte[] encode(UUID attempt, String part, Object value) {
        try { return encryption.encrypt(mapper.writeValueAsBytes(value), "work-verify:" + attempt + ":" + part); }
        catch (IOException failure) { throw new IllegalStateException("Cannot encode verify " + attempt, failure); }
    }

    private <T> T decode(UUID attempt, String part, byte[] value, Class<T> type) {
        try { return mapper.readValue(encryption.decrypt(value, "work-verify:" + attempt + ":" + part), type); }
        catch (IOException failure) { throw new IllegalStateException("Cannot decode verify " + attempt, failure); }
    }

    private int update(String sql, Object... args) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps.executeUpdate();
        } catch (SQLException failure) { throw database(failure); }
    }

    private static IllegalStateException database(SQLException failure) {
        return new IllegalStateException("A verify attempt could not be recorded", failure);
    }
}
