package dev.codespire.orchestrator.factory;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A cancel reaches the worker that takes the run, also one that was not there when somebody asked for it. */
@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class RunCancelsTest {

    @Inject
    RunCancels cancels;

    @Inject
    FactoryRunProjection runs;

    @Inject
    RunResultSaga saga;

    @Inject
    DataSource dataSource;

    /** What the broker was asked to take. */
    private final List<String> tried = new ArrayList<>();

    private boolean isBrokerAway;

    /** What a broker that is away answers. */
    private RuntimeException away = new IllegalStateException("TEST broker away");

    /** The one run whose cancel no broker will ever take. */
    private String refused;

    @BeforeEach
    void onlyTheCancelsOfThisTest() {
        execute("DELETE FROM run_cancel");
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void control(RunCommand command) {
                tried.add(command.runId());
                if (command.runId().equals(refused)) {
                    throw BrokerAckFailure.rejected("TEST-cancel", new RecordTooLargeException("TEST too large"));
                }
                if (isBrokerAway) {
                    throw away;
                }
            }
        }, RunCommandEmitter.class);
    }

    private String queuedRun() {
        String runId = "run::github:TEST-WS/TEST-REPO:TEST-cancel-" + UUID.randomUUID() + ":1";
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL", "main", "a".repeat(40),
                "TEST-branch", "TEST-bot", null), null, null));
        return runId;
    }

    private String cancelledRun() {
        String runId = queuedRun();
        given().contentType("application/json").body("{\"reason\":\"TEST-cancel\"}")
                .when().post("/api/runs/" + runId + "/cancel").then().statusCode(202);
        return runId;
    }

    private void execute(String sql, String... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                ps.setString(i + 1, values[i]);
            }
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void sentLongAgo(String runId) {
        execute("UPDATE run_cancel SET sent_at = now() - interval '1 minute' WHERE run_id = ?", runId);
    }

    private void becomes(String runId, String status) {
        execute("UPDATE factory_run SET status = ? WHERE run_id = ?", status, runId);
    }

    @Test
    void aCancelIsSentAtOnceAndNotAgainAtOnce() {
        String run = cancelledRun();
        assertEquals(List.of(run), tried);

        cancels.sweep();

        assertEquals(List.of(run), tried);
    }

    /** The answer was 202, so it must happen. */
    @Test
    void aCancelThatTheBrokerDidNotTakeIsSentLater() {
        isBrokerAway = true;
        String run = cancelledRun();
        isBrokerAway = false;

        cancels.sweep();
        cancels.sweep();

        assertEquals(List.of(run, run), tried, "the one that failed, and the one that did not");
    }

    @Test
    void aRunThatStartsHearsItsCancelAgain() {
        String run = cancelledRun();

        saga.on(new RunResult.RunStarted(run, "TEST-unit"));

        assertEquals(List.of(run, run), tried);
        assertEquals("running", runs.find(run).orElseThrow().status(), "its end is the worker's to say");
    }

    @Test
    void aStartWhoseCancelIsNotTakenIsCancelledByTheNextSweep() {
        String run = cancelledRun();
        isBrokerAway = true;
        saga.on(new RunResult.RunStarted(run, "TEST-unit"));
        isBrokerAway = false;

        cancels.sweep();

        assertEquals(List.of(run, run, run), tried);
    }

    @Test
    void aRunThatNobodyCancelledHearsNothing() {
        saga.on(new RunResult.RunStarted(queuedRun(), "TEST-unit"));

        assertEquals(List.of(), tried);
    }

    /** The worker that joins next reads the command, and has not read a cancel from before. */
    @Test
    void aWaitingRunHearsItAgainUntilItsCommandIsTooOldToWait() {
        String run = cancelledRun();
        sentLongAgo(run);
        cancels.sweep();
        assertEquals(List.of(run, run), tried);

        sentLongAgo(run);
        execute("UPDATE run_cancel SET requested_at = now() - interval '2 days' WHERE run_id = ?", run);
        cancels.sweep();

        assertEquals(List.of(run, run), tried);
    }

    @Test
    void aRunThatEndedHearsNothingMore() {
        isBrokerAway = true;
        String run = cancelledRun();
        isBrokerAway = false;
        runs.apply(new RunResult.RunFailed(run, "CANCELLED", "TEST cancelled", false, null, List.of()));
        assertEquals("cancelled", runs.find(run).orElseThrow().status());

        cancels.sweep();

        assertEquals(List.of(run), tried);
    }

    /** A repeat could meet a publication that a person allowed since, but one that was never sent still binds it. */
    @Test
    void aBuildThatWaitsForItsDeliveryHearsOnlyACancelThatWasNeverSent() {
        String sent = cancelledRun();
        sentLongAgo(sent);
        becomes(sent, "awaiting_delivery");
        isBrokerAway = true;
        String unsent = cancelledRun();
        becomes(unsent, "awaiting_delivery");
        isBrokerAway = false;
        tried.clear();

        cancels.sweep();
        sentLongAgo(unsent);
        cancels.sweep();

        assertEquals(List.of(unsent), tried);
    }

    /** It is the first of every sweep, because it was never sent. */
    @Test
    void aCancelThatCanNeverBeSentHoldsNoOtherBack() {
        isBrokerAway = true;
        refused = cancelledRun();
        String other = cancelledRun();
        isBrokerAway = false;
        tried.clear();

        cancels.sweep();

        assertEquals(List.of(refused, other), tried);
    }

    private static int cancelledFor(String run, String reason) {
        return given().contentType("application/json").body("{\"reason\":\"" + reason + "\"}")
                .when().post("/api/runs/" + run + "/cancel").statusCode();
    }

    @Test
    void theLongestReasonIsTaken() {
        String run = queuedRun();

        assertEquals(202, cancelledFor(run, "x".repeat(2_000)));
        assertEquals(List.of(run), tried);
    }

    @Test
    void aReasonThatIsTooLongIsRefusedAndNotStored() {
        assertEquals(400, cancelledFor(queuedRun(), "x".repeat(2_001)));

        cancels.sweep();
        assertEquals(List.of(), tried);
    }

    /** A batch locks the run, then stores its cancel. A person who cancels the same run meanwhile must take that order too. */
    @Test
    void aPersonAndABatchThatCancelOneRunDoNotWaitForEachOther() throws Exception {
        String run = queuedRun();
        try (ExecutorService person = Executors.newSingleThreadExecutor(); Connection batch = dataSource.getConnection()) {
            batch.setAutoCommit(false);
            try (PreparedStatement ps = batch.prepareStatement("SELECT 1 FROM factory_run WHERE run_id = ? FOR UPDATE")) {
                ps.setString(1, run);
                ps.executeQuery().close();
            }
            Future<?> asked = person.submit(() -> cancels.request(run, "TEST-cancel"));
            untilSomebodyWaitsForTheRun();

            RunCancels.record(batch, run, "TEST-withdrawn");
            batch.commit();

            asked.get(30, TimeUnit.SECONDS);
        }
        assertEquals(List.of(run), tried);
    }

    private void untilSomebodyWaitsForTheRun() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!isSomebodyWaiting()) {
            assertTrue(System.nanoTime() < deadline, "nobody waited for the row in 30 s");
            Thread.sleep(20);
        }
    }

    private boolean isSomebodyWaiting() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE '%run_cancel%'");
                ResultSet rs = ps.executeQuery()) {
            return rs.next();
        }
    }

    /** Unlike a cancel that the broker refuses for good: here the broker did not answer, so it may be away. */
    @Test
    void aSweepEndsAtTheFirstWithoutAnAnswer() {
        away = BrokerAckFailure.notAcknowledged("TEST no answer in time", null);
        aSweepEndsAtTheFirstThatIsNotTaken();
    }

    @Test
    void aSweepEndsAtTheFirstThatIsNotTaken() {
        isBrokerAway = true;
        cancelledRun();
        cancelledRun();
        tried.clear();

        cancels.sweep();

        assertEquals(1, tried.size(), "each more waits for the same broker");
    }
}
