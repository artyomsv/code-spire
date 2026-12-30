package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkCheckRerunMigrationTest {
    @Inject DataSource dataSource;

    @Test void flywayInstallsCheckMigrationsAfterTheVersionsReservedThroughV209() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement sql = c.createStatement();
             ResultSet rows = sql.executeQuery("""
                     SELECT script FROM flyway_schema_history
                     WHERE success AND version IN ('210', '211', '212') ORDER BY installed_rank
                     """)) {
            for (String script : java.util.List.of("V210__work_check_rerun_head.sql",
                    "V211__work_check_rerun_runs.sql", "V212__work_check_handoff.sql")) {
                assertTrue(rows.next(), script);
                // Quarkus can retain the classpath directory in Flyway history.
                String installed = rows.getString(1).replace('\\', '/');
                assertEquals(script, installed.substring(installed.lastIndexOf('/') + 1));
            }
            assertFalse(rows.next());
        }
    }

    @Test void preservesBothOldTriesAndEnforcesOnlyOneNewClaimPerQualifiedHead() throws Exception {
        String schema = "rerun_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection c = dataSource.getConnection(); Statement sql = c.createStatement()) {
            c.setAutoCommit(false);
            try {
                sql.execute("CREATE SCHEMA " + schema);
                sql.execute("SET LOCAL search_path TO " + schema);
                sql.execute("CREATE TABLE work_item(id text PRIMARY KEY)");
                sql.execute("INSERT INTO work_item VALUES ('one'), ('two')");
                sql.execute(migration("V200__work_check_rerun.sql"));
                sql.execute("""
                        INSERT INTO work_check_rerun(attempt_id,try,work_item_id,head_commit,state)
                        SELECT a,n,'one','old','asked' FROM (SELECT gen_random_uuid() a) attempt, generate_series(1,2) n
                        """);
                sql.execute(migration("V210__work_check_rerun_head.sql"));
                sql.execute(migration("V211__work_check_rerun_runs.sql"));
                verifyRows(sql);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    private void verifyRows(Statement sql) throws Exception {
        try (ResultSet rows = sql.executeQuery("SELECT count(*) FROM work_check_rerun WHERE repository_id IS NULL AND cardinality(run_ids)=0")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
        assertEquals(5, sql.executeUpdate("""
                INSERT INTO work_check_rerun(attempt_id,try,work_item_id,repository_id,pr_number,head_commit,state)
                SELECT gen_random_uuid(),1,item,md5(repo)::uuid,pr,head,'asked' FROM (VALUES
                  ('one','repo',1,'a'), ('one','repo',1,'a'), ('one','other',1,'a'),
                  ('two','repo',1,'a'), ('one','repo',2,'a'), ('one','repo',1,'b')
                ) v(item,repo,pr,head) ON CONFLICT DO NOTHING
                """));
    }

    private String migration(String file) throws Exception {
        try (InputStream sql = getClass().getResourceAsStream("/db/migration/" + file)) {
            return new String(sql.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
