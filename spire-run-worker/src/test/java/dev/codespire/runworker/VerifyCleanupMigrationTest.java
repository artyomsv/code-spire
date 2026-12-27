package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/** V7 on rows of an older worker, in a database of its own: the migrations name their schema, so a schema cannot do. */
@QuarkusTest
class VerifyCleanupMigrationTest {
    @ConfigProperty(name = "quarkus.datasource.jdbc.url")
    String url;

    @ConfigProperty(name = "quarkus.datasource.username")
    String username;

    @ConfigProperty(name = "quarkus.datasource.password")
    String password;

    private final String name = "test_v7_" + UUID.randomUUID().toString().replace("-", "");
    private PGSimpleDataSource server;
    private PGSimpleDataSource database;

    @BeforeEach
    void aDatabaseBeforeV7() throws SQLException {
        server = source();
        execute(server, "CREATE DATABASE " + name);
        database = source();
        database.setDatabaseName(name);
        migrate("6");
    }

    @AfterEach
    void dropIt() throws SQLException {
        execute(server, "DROP DATABASE " + name + " WITH (FORCE)");
    }

    /** An older worker finished an attempt also when its removal had failed, so its row proves no removal. */
    @Test
    void aFinishedCheckOwesARemovalWhileItsBuildIsKept() throws SQLException {
        build("TEST-waits", "'ready',NULL");
        build("TEST-released", "'finished',now()");
        check("TEST-waits", "finished");
        check("TEST-released", "finished");
        check("TEST-has-no-build", "finished");
        check("TEST-running", "running");

        migrate("7");

        assertEquals(List.of("TEST-running", "TEST-waits"), owed());
    }

    private void build(String runId, String stateAndRelease) throws SQLException {
        execute(database, "INSERT INTO runworker.work_run(run_id,binding,execution,ready_result,final_result,state,released_at)"
                + " VALUES ('" + runId + "','" + "a".repeat(64) + "','\\x00','\\x00','\\x00'," + stateAndRelease + ")");
    }

    private void check(String runId, String state) throws SQLException {
        execute(database, "INSERT INTO runworker.work_verify(attempt_id,run_id,command,result,state) VALUES ('"
                + UUID.randomUUID() + "','" + runId + "','\\x00','\\x00','" + state + "')");
    }

    private List<String> owed() throws SQLException {
        List<String> runs = new ArrayList<>();
        try (Connection c = database.getConnection(); Statement st = c.createStatement(); ResultSet rows = st.executeQuery(
                "SELECT run_id FROM runworker.work_verify WHERE cleaned_at IS NULL ORDER BY run_id")) {
            while (rows.next()) {
                runs.add(rows.getString(1));
            }
        }
        return runs;
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(database).schemas("runworker").defaultSchema("runworker").createSchemas(true)
                .target(target).load().migrate();
    }

    private PGSimpleDataSource source() {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(username);
        source.setPassword(password);
        return source;
    }

    private static void execute(PGSimpleDataSource source, String sql) throws SQLException {
        try (Connection c = source.getConnection(); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
