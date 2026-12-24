package dev.codespire.orchestrator.factory;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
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

    @BeforeEach
    void onlyTheCancelsOfThisTest() {
        execute("DELETE FROM run_cancel");
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void control(RunCommand command) {
                tried.add(command.runId());
                if (isBrokerAway) {
                    throw new IllegalStateException("TEST broker away");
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
        becomes(run, "cancelled");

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
