package dev.codespire.orchestrator.work;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A statement about the first send of a build waits for the row while the second send has it (artyomsv/code-spire#680). Postgres
 * then looks at the row of the build again, but at the row of the run as it was before the wait.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkSendRaceIT extends WorkStepsFixture {

    private static final Duration LIMIT = Duration.ofSeconds(15);

    @BeforeEach
    void aWorkerThatReadsEveryBuildIsKnown() throws SQLException {
        workerWithSlots(9);
    }

    /** @return the attempt of the second step, which waits */
    private UUID aStepWaits(int number) throws Exception {
        String id = building("autonomous", number, 2);
        saga.on(ready(last(), "c".repeat(40), "TEST-decision").withHeldIn(HeldIn.disk(null)));
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        return store.load(id).progress().attemptId();
    }

    private void theBrokerSays(RunLaunch.Outcome outcome, AtomicReference<RunCommand.ExecuteWorkRun> sent, Runnable before) {
        QuarkusMock.installMockForType(new WorkRunTransport() {
            @Override
            public RunLaunch.Outcome dispatch(RunCommand.ExecuteWorkRun command, RunTarget target) {
                sent.set(command);
                before.run();
                return outcome;
            }
        }, WorkRunTransport.class);
    }

    private static void change(Connection c, String sql, Object key) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, key);
            assertEquals(1, ps.executeUpdate());
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Not committed: both rows as they are after the build came back and a second claim took it. */
    private static void isSentAgain(Connection second, String runId, UUID attempt) {
        change(second, "UPDATE factory_run SET status='queued',failure_cause=NULL,failure_detail=NULL,ended_at=NULL,"
                + "started_at=started_at+interval '1 second' WHERE run_id=?", runId);
        change(second, "UPDATE work_run_effect SET state='uncertain',reason='dispatch_claimed',"
                + "dispatched_at=dispatched_at+interval '1 second' WHERE attempt_id=?", attempt);
    }

    private boolean isWaiting(String statement) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pg_stat_activity"
                + " WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?")) {
            ps.setString(1, statement);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The second send commits only when the statement of the first one waits for it. */
    private void waitsForTheSecondSend(Connection second, Future<?> first, String statement) throws Exception {
        await().atMost(LIMIT).until(() -> first.isDone() || isWaiting(statement));
        assertFalse(first.isDone(), "guards the guard: it waits for the row");
        second.commit();
        first.get(LIMIT.toSeconds(), TimeUnit.SECONDS);
    }

    private String rowOf(UUID attempt) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT state || ' ' || COALESCE(reason, '-') FROM work_run_effect WHERE attempt_id=?")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "no row";
            }
        }
    }

    /** Else the build counts as sent. When the second send is then refused, no sweep takes it and no worker has it. */
    @Test
    void theAnswerToTheFirstSendDoesNotSettleTheClaimItWaitedFor() throws Exception {
        UUID attempt = aStepWaits(391);
        AtomicReference<RunCommand.ExecuteWorkRun> sent = new AtomicReference<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor(); Connection second = dataSource.getConnection()) {
            second.setAutoCommit(false);
            try {
                theBrokerSays(new RunLaunch.Dispatched(), sent, () -> isSentAgain(second, sent.get().runId(), attempt));
                Future<Boolean> first = pool.submit(() -> dispatcher.dispatch(attempt));

                waitsForTheSecondSend(second, first, "UPDATE work_run_effect%SET state=$1%");
            } finally {
                second.rollback(); // Before the pool closes, which waits for its thread.
            }
        }

        assertEquals("uncertain dispatch_claimed", rowOf(attempt));
    }

    /** Else the build is sent a third time while the second command is at work. */
    @Test
    void theSweepDoesNotTakeBackTheClaimItWaitedFor() throws Exception {
        UUID attempt = aStepWaits(392);
        AtomicReference<RunCommand.ExecuteWorkRun> sent = new AtomicReference<>();
        theBrokerSays(new RunLaunch.Uncertain(new IllegalStateException("TEST-lost-ack")), sent, () -> { });
        dispatcher.dispatch(attempt);
        executeWith("UPDATE factory_run SET status='failed',failure_cause='DISPATCH_FAILED',ended_at=now() WHERE run_id=?", sent.get().runId());
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor(); Connection second = dataSource.getConnection()) {
            second.setAutoCommit(false);
            try {
                isSentAgain(second, sent.get().runId(), attempt);
                Future<?> sweep = pool.submit(queueRows::rearmNeverRan);

                waitsForTheSecondSend(second, sweep, "UPDATE work_run_effect e SET state='pending'%");
            } finally {
                second.rollback();
            }
        }

        assertEquals("uncertain dispatch_claimed", rowOf(attempt));
    }
}
