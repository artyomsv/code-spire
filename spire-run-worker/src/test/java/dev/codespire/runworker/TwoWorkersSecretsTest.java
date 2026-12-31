package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

@QuarkusTest
class TwoWorkersSecretsTest extends TwoWorkersCase {

    @Test
    void anIdleWorkerForgetsOnlyTheBuildItsSiblingReleased() throws SQLException {
        assertNotEquals(leases.ownerId(), other.leases.ownerId());
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        String runId = build.runId();
        assertTrue(runs.retire(runId, superseded(build)));
        String held = fixture.waiting().runId();
        assertNoActiveLeases();

        List<String> keys = List.of(runId, runId + LiveSecrets.STORE, runId + WorkRunWorker.PUBLICATION_SECRETS);
        try (TestLogSecrets secrets = new TestLogSecrets()) {
            keys.forEach(secrets::hold);
            secrets.hold(held);

            // Both workers share LiveSecrets in this JVM. Only the database should change here.
            assertTrue(other.runs.released(runId));
            keys.forEach(secrets::assertProtected);
            secrets.assertProtected(held);

            for (int tick = 0; tick < 2; tick++) {
                leases.heartbeat();
                keys.forEach(secrets::assertForgotten);
                secrets.assertProtected(held);
            }
        }
    }

    private void assertNoActiveLeases() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM runworker.run_lease WHERE owner_id=? AND preserved_at IS NULL")) {
            query.setString(1, leases.ownerId());
            try (ResultSet rows = query.executeQuery()) {
                assertFalse(rows.next(), "The worker must be idle before its heartbeat");
            }
        }
    }
}
