package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkActivityIntervalMigrationTest {
    @Inject DataSource dataSource;

    @Test void backfillSeesRunCompletionCommittedWhileUpgradeWaits() throws Exception {
        String schema = "activity_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String migration;
        try (var sql = getClass().getResourceAsStream("/db/migration/V154__work_activity_interval.sql")) {
            migration = new String(sql.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (var admin = dataSource.getConnection(); var setup = admin.createStatement()) {
            setup.execute("CREATE SCHEMA " + schema);
            try {
                // Copy column types without triggers or unrelated fixture constraints.
                for (String table : new String[]{"work_item", "work_item_gate", "work_phase_attempt",
                        "work_delivery_effect", "factory_run"}) {
                    setup.execute("CREATE TABLE " + schema + "." + table + " AS SELECT * FROM " + table + " WITH NO DATA");
                }
                setup.execute("ALTER TABLE " + schema + ".work_item ADD PRIMARY KEY (id)");
                setup.execute("INSERT INTO " + schema + ".work_item(id,generation,workflow_status,updated_at)"
                        + " VALUES ('TEST-idle',1,'not_eligible',now())");
                setup.execute("INSERT INTO " + schema + ".work_phase_attempt(id,work_item_id,generation,state)"
                        + " VALUES (gen_random_uuid(),'TEST-idle',1,'completed')");
                setup.execute("INSERT INTO " + schema + ".factory_run(work_phase_attempt_id,status,started_at)"
                        + " SELECT id,'running',now() FROM " + schema + ".work_phase_attempt");
                raceCompletion(schema, migration);
                try (var rows = setup.executeQuery("SELECT * FROM " + schema + ".work_activity_interval")) {
                    assertFalse(rows.next(), "The completed run was the only reason to poll");
                }
            } finally {
                setup.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private void raceCompletion(String schema, String migration) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var worker = dataSource.getConnection(); var write = worker.createStatement()) {
            worker.setAutoCommit(false);
            try {
                assertEquals(1, write.executeUpdate("UPDATE " + schema + ".factory_run SET status='succeeded',ended_at=now()"));
                var upgrade = pool.submit(() -> {
                    try (var c = dataSource.getConnection(); var statement = c.createStatement()) {
                        c.setAutoCommit(false);
                        try {
                            statement.execute("SET LOCAL search_path TO " + schema);
                            statement.execute(migration);
                            c.commit();
                        } finally {
                            c.rollback();
                        }
                    }
                    return true;
                });
                await().pollInSameThread().atMost(Duration.ofSeconds(15))
                        .until(() -> upgrade.isDone() || blocksUpgrade(worker));
                worker.commit();
                assertTrue(upgrade.get(15, TimeUnit.SECONDS));
            } finally {
                worker.rollback();
            }
        }
    }

    private boolean blocksUpgrade(Connection worker) throws SQLException {
        try (var statement = worker.createStatement(); var rows = statement.executeQuery("""
                SELECT 1 FROM pg_locks WHERE NOT granted AND pg_backend_pid() = ANY(pg_blocking_pids(pid))
                """)) {
            return rows.next();
        }
    }
}
