package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureCause;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class RunFailureCauseMigrationTest {

    @Inject
    DataSource dataSource;

    @Test
    void upgradingKeepsExistingFailuresAndOpenRunsAndStillRejectsUnknownCauses() throws SQLException {
        String schema = "test_run_cause_" + UUID.randomUUID().toString().replace("-", "");
        try {
            FluentConfiguration migrations = migrations(schema);
            migrations.target("214").load().migrate();
            upgrade(schema);
        } finally {
            try (Connection cleanup = dataSource.getConnection(); Statement drop = cleanup.createStatement()) {
                drop.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    private FluentConfiguration migrations(String schema) {
        return Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema);
    }

    private void upgrade(String schema) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            String previous = connection.getSchema();
            try {
                connection.setSchema(schema);
                seed(statement);
                migrations(schema).load().migrate();
                checkRows(statement);
                checkConstraint(connection);
            } finally {
                connection.setSchema(previous);
            }
        }
    }

    private static void checkRows(Statement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery("SELECT run_id, failure_cause FROM factory_run ORDER BY run_id")) {
            assertTrue(rows.next());
            assertEquals("TEST-failed", rows.getString(1));
            assertEquals("AGENT_FAILED", rows.getString(2));
            assertTrue(rows.next());
            assertEquals("TEST-queued", rows.getString(1));
            assertNull(rows.getString(2));
            assertFalse(rows.next());
        }
    }

    private static void checkConstraint(Connection connection) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE factory_run SET failure_cause = ? WHERE run_id = 'TEST-failed'")) {
            for (RunFailureCause cause : RunFailureCause.values()) {
                update.setString(1, cause.name());
                assertEquals(1, update.executeUpdate(), cause.name());
            }
            update.setString(1, "TEST_UNKNOWN");
            SQLException rejected = assertThrows(SQLException.class, update::executeUpdate);
            assertEquals("23514", rejected.getSQLState());
            assertTrue(rejected.getMessage().contains("factory_run_failure_cause_closed"));
        }
    }

    private static void seed(Statement statement) throws SQLException {
        statement.executeUpdate("""
                INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status,
                                         harness, model, base_branch, base_commit, branch, failure_cause, ended_at)
                VALUES ('TEST-failed', 'github', 'TEST', 'repo', 'one', 1, 'failed',
                        'codex', 'TEST-model', 'main', 'TEST-sha', 'TEST-one', 'AGENT_FAILED', now()),
                       ('TEST-queued', 'github', 'TEST', 'repo', 'two', 1, 'queued',
                        'codex', 'TEST-model', 'main', 'TEST-sha', 'TEST-two', NULL, NULL)
                """);
    }
}
