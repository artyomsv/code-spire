package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import javax.sql.DataSource;

/**
 * The permits that this worker did not take, because the build store gave no answer, and those that it took and gave back,
 * because their publisher could not read the store. The orchestrator takes such a permit back and sends another one, so a
 * second copy of it must never publish: {@link WorkPublicationClaims} reads this table. It is an outbox too: the report is sent until the broker has it.
 */
@ApplicationScoped
public class DeclinedPermits {

    private static final int BATCH = 20;

    /** A permit that was given back: its build waits, and the arm may still have its publisher. */
    private record GivenBack(PublicationKey binding, UUID permit) {
    }

    /** A build that waits after a give-back, and the permit whose publisher the arm may still have. */
    record Left(String runId, UUID permit) {
    }

    /** A claim of an older worker wrote no time of the permit. */
    private static final String WAIT_AGAIN = """
            UPDATE runworker.work_run SET state='ready',updated_at=now()
            WHERE run_id=? AND permit_id=? AND state='publishing'
                AND (permit_issued_at IS NULL OR permit_issued_at=?)
            """;

    private static final String WAIT_AGAIN_UNSTARTED = WAIT_AGAIN + " AND publisher_started_at IS NULL";

    @Inject
    DataSource dataSource;

    @Inject
    RunRuntime runtime;

    /**
     * How long {@link #clearGivenBack} waits for the build. A permit that finds a longer removal at work is not taken, and
     * the orchestrator sends another. Not final: a test waits less.
     */
    Duration clearWait = Duration.ofSeconds(30);

    /**
     * Written under the build's lock, like the claim of a permit, so of one permit only one of the two happens.
     *
     * @return false when the build does not wait any more, so another copy of the permit was claimed
     */
    boolean decline(RunCommand.PublishWorkRun request) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            boolean isDeclined = declinedOrRolledBack(c, request);
            c.commit();
            return isDeclined;
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private boolean declinedOrRolledBack(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        try {
            // Nobody waits for a permit that has expired.
            HeldBuildRows.limitLockWaits(c, Duration.between(Instant.now(), request.permit().expiresAt()));
            HeldBuildRows.lock(c, request.runId());
            if (!HeldBuildRows.isReady(c, request.runId())) {
                return false;
            }
            insert(c, request);
            return true;
        } catch (SQLException failure) {
            c.rollback();
            throw failure;
        }
    }

    /**
     * Takes back a permit that was claimed and whose publisher could not get the build: the build waits again, and the
     * permit is declined, in one commit. After it the next permit may publish, so call this only when it is certain that
     * nothing was pushed.
     *
     * @return false when the build is no longer being published with this permit; then nothing was changed
     */
    boolean giveBack(RunCommand.PublishWorkRun request) {
        return isGivenBack(request, WAIT_AGAIN);
    }

    /**
     * {@link #giveBack} for a caller that knows only from a missing mark that nothing was pushed. The mark is looked at in
     * the same statement, because the publisher may be started meanwhile.
     */
    boolean giveBackUnstarted(RunCommand.PublishWorkRun request) {
        return isGivenBack(request, WAIT_AGAIN_UNSTARTED);
    }

    private boolean isGivenBack(RunCommand.PublishWorkRun request, String waitAgain) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            boolean isGivenBack = givenBackOrRolledBack(c, request, waitAgain);
            c.commit();
            return isGivenBack;
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private boolean givenBackOrRolledBack(Connection c, RunCommand.PublishWorkRun request, String waitAgain)
            throws SQLException {
        try {
            // Not by the permit, which may have expired: a wait that is over throws, and the recovery tries again.
            HeldBuildRows.limitLockWaits(c, HeldBuildUsers.LIMIT);
            HeldBuildRows.lock(c, request.runId());
            if (!waitsAgain(c, request, waitAgain)) {
                return false;
            }
            insert(c, request);
            return true;
        } catch (SQLException failure) {
            c.rollback();
            throw failure;
        }
    }

    /**
     * Takes from the arm what it still has of a permit that was given back, or its next publisher would only read that old
     * end again. {@link #waitsAgain} alone leaves a build that waits and has a permit, so the row proves that this permit
     * pushed nothing. The build's lock is held meanwhile: a claim takes it too and moves the row on, so the publisher of a
     * permit that may have pushed is never taken away here. Once the arm has nothing more, the row forgets the permit. A
     * build of another arm is left alone: this one would find nothing, and the row would forget what that one still has.
     *
     * @param takeBack may throw; then the next permit must not be claimed, and a later call tries again
     */
    void clearGivenBack(String runId, BiConsumer<PublicationKey, UUID> takeBack) {
        try (Connection c = dataSource.getConnection()) {
            if (givenBackOf(c, runId).isEmpty()) {
                return; // The ordinary build: it waits for no lock.
            }
            c.setAutoCommit(false);
            clearLocked(c, runId, takeBack);
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private void clearLocked(Connection c, String runId, BiConsumer<PublicationKey, UUID> takeBack)
            throws SQLException {
        try {
            HeldBuildRows.limitLockWaits(c, clearWait);
            HeldBuildRows.lock(c, runId);
            Optional<GivenBack> left = givenBackOf(c, runId);
            if (left.isPresent()) {
                takeBack.accept(left.orElseThrow().binding(), left.orElseThrow().permit());
                HeldBuildRows.forgetPermit(c, runId);
                c.commit();
            }
        } finally {
            c.rollback(); // Frees the lock. After the commit there is nothing left to undo.
        }
    }

    /**
     * The builds of an arm that wait after a give-back and were not cleared. In a new order each time, so that a publisher
     * whose removal fails holds up no other one.
     */
    List<Left> leftOn(String arm) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT run_id,permit_id FROM runworker.work_run
                WHERE state='ready' AND permit_id IS NOT NULL AND held_by=? ORDER BY random() LIMIT ?
                """)) {
            ps.setString(1, arm);
            ps.setInt(2, BATCH);
            List<Left> left = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    left.add(new Left(rows.getString(1), rows.getObject(2, UUID.class)));
                }
            }
            return List.copyOf(left);
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private Optional<GivenBack> givenBackOf(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT binding,permit_id FROM runworker.work_run
                WHERE run_id=? AND state='ready' AND permit_id IS NOT NULL AND held_by=?
                """)) {
            ps.setString(1, runId);
            ps.setString(2, runtime.type().name());
            try (ResultSet row = ps.executeQuery()) {
                return row.next()
                        ? Optional.of(new GivenBack(new PublicationKey(row.getString(1)), row.getObject(2, UUID.class)))
                        : Optional.empty();
            }
        }
    }

    /** The only writer of a build that waits and has a permit: {@link #clearGivenBack} reads that as "nothing was pushed". */
    private static boolean waitsAgain(Connection c, RunCommand.PublishWorkRun request, String waitAgain) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(waitAgain)) {
            ps.setString(1, request.runId());
            ps.setObject(2, request.permit().deliveryAttemptId());
            ps.setTimestamp(3, Timestamp.from(request.permit().issuedAt()));
            return ps.executeUpdate() == 1;
        }
    }

    /** A permit lives for minutes. After a day neither its copy nor its report can change anything. */
    private static void deleteOld(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM runworker.work_publication_declined WHERE expires_at < now() - interval '1 day'")) {
            ps.executeUpdate();
        }
    }

    private static void insert(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        deleteOld(c);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO runworker.work_publication_declined(attempt_id,issued_at,expires_at,run_id) VALUES (?,?,?,?)
                ON CONFLICT DO NOTHING
                """)) {
            ps.setObject(1, request.permit().deliveryAttemptId());
            ps.setTimestamp(2, Timestamp.from(request.permit().issuedAt()));
            ps.setTimestamp(3, Timestamp.from(request.permit().expiresAt()));
            ps.setString(4, request.runId());
            ps.executeUpdate();
        }
    }

    boolean isDeclined(RunCommand.PublishWorkRun request) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_publication_declined WHERE attempt_id=? AND issued_at=?")) {
            ps.setObject(1, request.permit().deliveryAttemptId());
            ps.setTimestamp(2, Timestamp.from(request.permit().issuedAt()));
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /** What the orchestrator was not told yet. */
    List<RunWorkStoreUnavailable> unreported() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT run_id,attempt_id,issued_at FROM runworker.work_publication_declined
                WHERE reported_at IS NULL ORDER BY issued_at LIMIT ?
                """)) {
            ps.setInt(1, BATCH);
            List<RunWorkStoreUnavailable> reports = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    reports.add(new RunWorkStoreUnavailable(rows.getString(1), rows.getObject(2, UUID.class),
                            rows.getTimestamp(3).toInstant()));
                }
            }
            return List.copyOf(reports);
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    void reported(RunWorkStoreUnavailable report) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_publication_declined SET reported_at=now() WHERE attempt_id=? AND issued_at=?")) {
            ps.setObject(1, report.attemptId());
            ps.setTimestamp(2, Timestamp.from(report.permitIssuedAt()));
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private static IllegalStateException failed(SQLException failure) {
        return new IllegalStateException("A permit that was not taken could not be read or recorded", failure);
    }
}
