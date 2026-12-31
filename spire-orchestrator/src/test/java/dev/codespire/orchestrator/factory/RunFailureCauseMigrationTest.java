package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureCause;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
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
        var migrations = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema);
        migrations.target("214").load().migrate();
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            String previous = connection.getSchema();
            try {
                connection.setSchema(schema);
                seed(statement);
                Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();

                try (var rows = statement.executeQuery("SELECT run_id, failure_cause FROM factory_run ORDER BY run_id")) {
                    assertTrue(rows.next());
                    assertEquals("TEST-failed", rows.getString(1));
                    assertEquals("AGENT_FAILED", rows.getString(2));
                    assertTrue(rows.next());
                    assertEquals("TEST-queued", rows.getString(1));
                    assertNull(rows.getString(2));
                    assertFalse(rows.next());
                }

                try (var update = connection.prepareStatement(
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
            } finally {
                connection.setSchema(previous);
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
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
