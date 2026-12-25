package dev.codespire.orchestrator.factory;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.junit.jupiter.api.BeforeEach;

/** The stored cancels on the real database, and a broker that the test plays. */
abstract class RunCancelsCase {

    @Inject
    RunCancels cancels;

    @Inject
    FactoryRunProjection runs;

    @Inject
    RunResultSaga saga;

    @Inject
    DataSource dataSource;

    /** What the broker was asked to take. */
    final List<String> tried = new CopyOnWriteArrayList<>();

    boolean isBrokerAway;

    /** What a broker that is away answers. */
    RuntimeException away = new IllegalStateException("TEST broker away");

    /** The runs whose cancel no broker will ever take. */
    final Set<String> refused = new HashSet<>();

    /** The runs whose cancel gets no answer, while the others are taken. */
    final Set<String> unanswered = new HashSet<>();

    /** Runs while a cancel is on its way. */
    volatile Consumer<String> whileSending = run -> { };

    @BeforeEach
    void onlyTheCancelsOfThisTest() {
        execute("DELETE FROM run_cancel");
        QuarkusMock.installMockForType(new RunCancelWaker() {
            @Override
            public void soon(Runnable sweep) {
                sweep.run();
            }
        }, RunCancelWaker.class);
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void control(RunCommand command) {
                answer(command.runId());
            }
        }, RunCommandEmitter.class);
    }

    private void answer(String runId) {
        tried.add(runId);
        whileSending.accept(runId);
        if (refused.contains(runId)) {
            throw BrokerAckFailure.rejected("TEST-cancel", new RecordTooLargeException("TEST too large"));
        }
        if (unanswered.contains(runId)) {
            throw BrokerAckFailure.notAcknowledged("TEST no answer in time", null);
        }
        if (isBrokerAway) {
            throw away;
        }
    }

    String queuedRun() {
        String runId = "run::github:TEST-WS/TEST-REPO:TEST-cancel-" + UUID.randomUUID() + ":1";
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL", "main", "a".repeat(40),
                "TEST-branch", "TEST-bot", null), null, null));
        return runId;
    }

    String cancelledRun() {
        String runId = queuedRun();
        given().contentType("application/json").body("{\"reason\":\"TEST-cancel\"}")
                .when().post("/api/runs/" + runId + "/cancel").then().statusCode(202);
        return runId;
    }

    void execute(String sql, String... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                ps.setString(i + 1, values[i]);
            }
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Its next try has come. */
    void sentLongAgo(String runId) {
        execute("UPDATE run_cancel SET sent_at = now() - interval '1 minute', next_try_at = now() WHERE run_id = ?", runId);
    }

    void becomes(String runId, String status) {
        execute("UPDATE factory_run SET status = ? WHERE run_id = ?", status, runId);
    }
}
