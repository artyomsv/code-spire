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
 * The permits that this worker did not take, and those that it took and gave back: the build store gave no answer, or the
 * publisher could not be made ready. The orchestrator takes such a permit back and sends another one, so a second copy of it
 * must never publish: {@link WorkPublicationClaims} reads this table. It is an outbox too: the report is sent until the
 * broker has it.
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

    /**
     * What changes the row of a build that waits again, and the cause that its report names.
     *
     * @param owner the one worker that may have the lease, for a statement that asks for it; null for the others
     */
    private record Return(String waitAgain, String cause, String owner) {
    }

    /** A claim of an older worker wrote no time of the permit. */
    private static final String WAIT_AGAIN = """
            UPDATE runworker.work_run SET state='ready',updated_at=now()
            WHERE run_id=? AND permit_id=? AND state='publishing'
                AND (permit_issued_at IS NULL OR permit_issued_at=?)
            """;

    private static final String WAIT_AGAIN_UNSTARTED = WAIT_AGAIN + " AND publisher_started_at IS NULL";

    /** A recovery takes the lease under the build's lock before it starts a publisher, and an arm can keep that mark for itself. */
    private static final String WAIT_AGAIN_OWN = WAIT_AGAIN_UNSTARTED + """
             AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id<>?)
            """;

    @Inject
    DataSource dataSource;

    @Inject
    RunRuntime runtime;

    /**
     * How long {@link #clearGivenBack} waits for the build. A permit that finds a longer removal at work is not taken, and
     * the orchestrator sends another. Not final: a test waits less.
     */
    Duration clearWait = Duration.ofSeconds(30);

    /** {@link #decline(RunCommand.PublishWorkRun, String)}, because the build store gave no answer. */
    boolean decline(RunCommand.PublishWorkRun request) {
        return decline(request, null);
    }

    /**
     * Written under the build's lock, like the claim of a permit, so of one permit only one of the two happens.
     *
     * @param cause as {@link RunWorkStoreUnavailable#cause}
     * @return false when the build does not wait any more, so another copy of the permit was claimed
     */
    boolean decline(RunCommand.PublishWorkRun request, String cause) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            boolean isDeclined = declinedOrRolledBack(c, request, cause);
            c.commit();
            return isDeclined;
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private boolean declinedOrRolledBack(Connection c, RunCommand.PublishWorkRun request, String cause)
            throws SQLException {
        try {
            // Nobody waits for a permit that has expired.
            HeldBuildRows.limitLockWaits(c, Duration.between(Instant.now(), request.permit().expiresAt()));
            HeldBuildRows.lock(c, request.runId());
            if (!HeldBuildRows.isReady(c, request.runId())) {
                return false;
            }
            DeclinedRows.insert(c, request, cause);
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
     * @param cause as {@link RunWorkStoreUnavailable#cause}: null means that the build store gave no answer
     * @return false when the build is no longer being published with this permit; then nothing was changed
     */
    boolean giveBack(RunCommand.PublishWorkRun request, String cause) {
        return isGivenBack(request, new Return(WAIT_AGAIN, cause, null));
    }

    /**
     * {@link #giveBack} for a caller that knows only from a missing mark that nothing was pushed. The mark is looked at in
     * the same statement, because the publisher may be started meanwhile. The store was not asked, so it is not to blame.
     */
    boolean giveBackUnstarted(RunCommand.PublishWorkRun request) {
        return isGivenBack(request, new Return(WAIT_AGAIN_UNSTARTED, RunWorkStoreUnavailable.PUBLISHER_NOT_READY, null));
    }

    /** The same for the worker that claimed the permit and asked for no publisher: not once another one took it over. */
    boolean giveBackOwn(RunCommand.PublishWorkRun request, String ownerId) {
        return isGivenBack(request, new Return(WAIT_AGAIN_OWN, RunWorkStoreUnavailable.PUBLISHER_NOT_READY, ownerId));
    }

    private boolean isGivenBack(RunCommand.PublishWorkRun request, Return back) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            boolean isGivenBack = givenBackOrRolledBack(c, request, back);
            c.commit();
            return isGivenBack;
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private boolean givenBackOrRolledBack(Connection c, RunCommand.PublishWorkRun request, Return back)
            throws SQLException {
        try {
            // Not by the permit, which may have expired: a wait that is over throws, and the recovery tries again.
            HeldBuildRows.limitLockWaits(c, HeldBuildUsers.LIMIT);
            HeldBuildRows.lock(c, request.runId());
            if (!waitsAgain(c, request, back)) {
                return false;
            }
            DeclinedRows.insert(c, request, back.cause());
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
    private static boolean waitsAgain(Connection c, RunCommand.PublishWorkRun request, Return back) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(back.waitAgain())) {
            ps.setString(1, request.runId());
            ps.setObject(2, request.permit().deliveryAttemptId());
            ps.setTimestamp(3, Timestamp.from(request.permit().issuedAt()));
            if (back.owner() != null) {
                ps.setString(4, back.owner());
            }
            return ps.executeUpdate() == 1;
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
        return unreported(UnsentRows.SOME);
    }

    List<RunWorkStoreUnavailable> unreported(UnsentRows chosen) {
        try (Connection c = dataSource.getConnection()) {
            return DeclinedRows.unreported(c, chosen);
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
