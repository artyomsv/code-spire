package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** One case about the users of a held build: both work consumers on the real database, and a fake runtime. */
abstract class HeldBuildCase {
    static final String COULD_NOT_RUN = "verify_could_not_run";
    static final List<String> TABLES =
            List.of("work_verify", "work_publication_revocation", "work_publication_declined", "work_guest", "work_run", "run_claim",
                    "run_lease");

    @Inject
    WorkRunStore runs;

    @Inject
    WorkVerifyStore verifies;

    @Inject
    RunClaimStore claims;

    @Inject
    WorkspaceLeases leases;

    @Inject
    DeclinedPermits declined;

    @Inject
    PublicationPlaces places;

    @Inject
    GuestRows guests;

    @Inject
    DataSource dataSource;

    final ExecutorService threads = Executors.newCachedThreadPool();
    /** Shorter than the real limit, for the cases in which a check never ends. */
    volatile Duration limit = HeldBuildUsers.LIMIT;
    HeldBuildUsers users;
    WorkPublicationClaims publications;
    HeldBuildFixture fixture;

    @BeforeEach
    void wire() throws SQLException {
        // The start of the application is its only sign of life here, and a case has host A silent or alive as it needs it.
        execute("UPDATE runworker.run_host SET seen_at=NULL WHERE host=?", "docker:" + TestHosts.APPLICATION);
        users = limitedUsers();
        fixture = new HeldBuildFixture(runs, verifies, users);
        users.runtime = fixture.runtime;
        users.registry = fixture.builds.registry;
        users.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        publications = new WorkPublicationClaims();
        publications.dataSource = dataSource;
        publications.store = runs;
        publications.leases = leases;
        publications.users = users;
        publications.host = users.host;
        fixture.builds.publications = publications;
        fixture.builds.declined = declined;
        fixture.builds.places = places;
        fixture.builds.guests = guests;
        fixture.builds.claims = claims;
        fixture.checks.claims = claims;
        fixture.builds.leases = leases;
    }

    HeldBuildUsers limitedUsers() {
        HeldBuildUsers limited = new HeldBuildUsers() {
            @Override boolean endChecks(String heldRunId, Duration asked) {
                return super.endChecks(heldRunId, asked.compareTo(limit) < 0 ? asked : limit);
            }

            @Override boolean end(String heldRunId, List<UUID> attempts, Duration asked) {
                return super.end(heldRunId, attempts, asked.compareTo(limit) < 0 ? asked : limit);
            }
        };
        limited.dataSource = dataSource;
        limited.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
        limited.pause = Duration.ofMillis(20);
        return limited;
    }

    @AfterEach
    void deleteExactFixtures() throws Exception {
        fixture.beforeTheFirstObject.countDown();
        fixture.runtime.removalFails = false;
        fixture.runtime.duringRemoval = attempt -> { };
        until(this::everyThreadHasEnded);
        for (String id : fixture.ids) {
            for (String table : TABLES) {
                delete(table, id);
            }
            LiveSecrets.forget(id);
            LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS);
        }
    }

    /** Ends what a failed test left behind: a check of it may still be about to start. */
    private boolean everyThreadHasEnded() {
        for (UUID attempt : List.copyOf(fixture.runtime.live.keySet())) {
            fixture.runtime.removeVerify(null, attempt);
        }
        threads.shutdown();
        return threads.isTerminated();
    }

    private void delete(String table, String runId) throws SQLException {
        execute("DELETE FROM runworker." + table + " WHERE run_id=?", runId);
    }

    void execute(String sql, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            ps.executeUpdate();
        }
    }

    static void until(BooleanSupplier happened) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!happened.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "TEST waited 30 s for something that never happened");
            Thread.sleep(20);
        }
    }

    Future<?> startsChecking(RunCommand.VerifyWork check) throws InterruptedException {
        Future<?> running = threads.submit(() -> fixture.check(check));
        until(() -> fixture.runtime.live.containsKey(check.attemptId()));
        return running;
    }

    /** A check of this build that ended by itself, and whose removal failed. */
    RunCommand.VerifyWork leavesSomethingBehind(RunCommand.ExecuteWorkRun held) {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.passes.add(check.attemptId());
        fixture.runtime.removalFails = true;
        fixture.check(check);
        return check;
    }

    WorkRunStore.Held rowOf(RunCommand.ExecuteWorkRun build) {
        return runs.find(build.runId()).orElseThrow(() -> new AssertionError("no row of the build " + build.runId()));
    }

    RunResult.RunFailed failureOf(RunCommand.ExecuteWorkRun build) {
        return assertInstanceOf(RunResult.RunFailed.class, rowOf(build).terminal());
    }

    static RunResult.RunFailed superseded(RunCommand.ExecuteWorkRun build) {
        return new RunResult.RunFailed(build.runId(), "CANCELLED", "TEST superseded", false, null, List.of());
    }

    /** As the orchestrator issues it: the database has no smaller part of a second. */
    static RunCommand.PublishWorkRun permitOf(RunCommand.ExecuteWorkRun held) {
        WorkPublicationPermit permit = HeldBuildFixture.permitOf(held).permit();
        return HeldBuildFixture.permitOf(held).withPermit(new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(),
                permit.head(), permit.issuedAt().truncatedTo(ChronoUnit.MICROS), permit.expiresAt(), permit.protectedPaths()));
    }

    /** The next permit of the same delivery. */
    static RunCommand.PublishWorkRun later(RunCommand.PublishWorkRun declined) {
        WorkPublicationPermit permit = declined.permit();
        return declined.withPermit(new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(), permit.head(),
                permit.issuedAt().plusSeconds(1), permit.expiresAt(), permit.protectedPaths()));
    }

    /** The checks of the build that the next user must end or remove. */
    List<UUID> owedChecks(RunCommand.ExecuteWorkRun held) {
        try (Connection c = dataSource.getConnection()) {
            return HeldBuildRows.owedChecks(c, users.host, held.runId());
        } catch (SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    /** Someone who has a build for itself, on this host and on all others, and how many wait for exactly that. */
    final class LockHolder implements AutoCloseable {
        private final Connection connection;
        private final int process;

        LockHolder(RunCommand.ExecuteWorkRun held) throws SQLException {
            this(held, users.host);
        }

        LockHolder(RunCommand.ExecuteWorkRun held, RunHost host) throws SQLException {
            connection = dataSource.getConnection();
            connection.setAutoCommit(false);
            HeldBuildRows.lockAlone(connection, host, held.runId());
            HeldBuildRows.lock(connection, held.runId());
            try (PreparedStatement ps = connection.prepareStatement("SELECT pg_backend_pid()"); ResultSet row = ps.executeQuery()) {
                row.next();
                process = row.getInt(1);
            }
        }

        int waiting() {
            try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                    SELECT count(*) FROM pg_locks held JOIN pg_locks waits ON waits.locktype='advisory' AND NOT waits.granted
                        AND waits.database=held.database AND waits.classid=held.classid
                        AND waits.objid=held.objid AND waits.objsubid=held.objsubid
                    WHERE held.locktype='advisory' AND held.granted AND held.pid=?
                    """)) {
                ps.setInt(1, process);
                return count(ps);
            } catch (SQLException unreadable) {
                throw new IllegalStateException(unreadable);
            }
        }

        /** The database ends the statements that wait for a lock of this holder, as it does after a lock timeout. */
        void refuseWaiting() throws SQLException {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT pg_cancel_backend(pid) FROM pg_locks WHERE NOT granted AND ?=ANY(pg_blocking_pids(pid))")) {
                ps.setInt(1, process);
                ps.executeQuery().close();
            }
        }

        private static int count(PreparedStatement query) throws SQLException {
            try (ResultSet row = query.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        }

        @Override public void close() throws SQLException {
            try {
                connection.rollback();
            } finally {
                connection.close();
            }
        }
    }
}
