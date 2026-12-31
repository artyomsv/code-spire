package dev.codespire.runworker;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
class ReleasedBuildSecretsTest {
    @Inject
    DataSource dataSource;

    @Inject
    WorkspaceLeases leases;

    private final String prefix = "TEST-release::" + UUID.randomUUID() + ":";
    private final String released = prefix + "released";
    private final String finished = prefix + "finished";
    private final String pending = prefix + "pending";
    private final String active = prefix + "active";

    @AfterEach
    void removeRows() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement delete = connection.prepareStatement("DELETE FROM runworker.work_run WHERE run_id LIKE ?")) {
            delete.setString(1, prefix + "%");
            delete.executeUpdate();
        }
    }

    private void insertRuns() throws SQLException {
        String insert = """
                INSERT INTO runworker.work_run
                    (run_id, binding, execution, state, final_result, final_sent_at, release_pending, released_at)
                VALUES (?, repeat('a',64), ''::bytea, 'finished', ''::bytea, now(), false, now()),
                       (?, repeat('b',64), ''::bytea, 'finished', ''::bytea, now(), false, NULL),
                       (?, repeat('c',64), ''::bytea, 'finished', ''::bytea, now(), true, NULL),
                       (?, repeat('d',64), ''::bytea, 'building', NULL, NULL, false, NULL)
                """;
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(insert)) {
            statement.setString(1, released);
            statement.setString(2, finished);
            statement.setString(3, pending);
            statement.setString(4, active);
            assertEquals(4, statement.executeUpdate());
        }
    }

    @Test
    void onlyCommittedReleasesEndLogProtection() throws SQLException {
        insertRuns();
        List<String> removed = List.of(released, released + LiveSecrets.STORE, released + WorkRunWorker.PUBLICATION_SECRETS);
        List<String> retained = List.of(finished, pending, active, prefix + "missing",
                released + WorkVerifyWorker.CHECK_SECRETS + UUID.randomUUID(), "sign-in:" + UUID.randomUUID());
        try (TestLogSecrets secrets = new TestLogSecrets()) {
            removed.forEach(secrets::hold);
            retained.forEach(secrets::hold);
            for (int tick = 0; tick < 2; tick++) {
                leases.heartbeat();
                removed.forEach(secrets::assertForgotten);
                retained.forEach(secrets::assertProtected);
            }
        }
    }

    @Test
    void aReleaseIsInvisibleUntilCommit() throws SQLException {
        insertRuns();
        try (TestLogSecrets secrets = new TestLogSecrets();
                Connection writer = dataSource.getConnection();
                PreparedStatement release = writer.prepareStatement("UPDATE runworker.work_run SET released_at=now() WHERE run_id=?")) {
            secrets.hold(finished);
            writer.setAutoCommit(false);
            release.setString(1, finished);
            assertEquals(1, release.executeUpdate());
            leases.heartbeat();
            secrets.assertProtected(finished);
            writer.commit();
            leases.heartbeat();
            secrets.assertForgotten(finished);
        }
    }
}
