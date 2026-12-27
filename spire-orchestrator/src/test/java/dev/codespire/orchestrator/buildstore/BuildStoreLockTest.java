package dev.codespire.orchestrator.buildstore;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A save holds the setting from the check of the revision to the commit. Each test stops a save in its middle, with a row that
 * the test holds, and looks whether another save could begin.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class BuildStoreLockTest extends BuildStoreFixture {

    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private static final int LIMIT_SECONDS = 20;

    @Test
    void aSaveOfAStoreHoldsTheSettingToItsEnd() throws Exception {
        String samePlace = "INSERT INTO build_store (id, endpoint, region, bucket, path_prefix, path_style, access_key_enc,"
                + " secret_key_enc) VALUES (gen_random_uuid(), '" + ENDPOINT + "', 'TEST', 'test-bucket', '', TRUE, '', '')";
        holdsTheSettingWhile(samePlace, store("test-bucket", ""));
        assertEquals(1, rows("SELECT id FROM build_store").size());
    }

    @Test
    void aSaveOfDiskHoldsTheSettingToItsEnd() throws Exception {
        save(store("test-bucket", "")).statusCode(200);
        holdsTheSettingWhile("UPDATE build_store SET region = 'TEST'", disk());
        assertEquals(List.of("f"), rows("SELECT retired_at IS NULL FROM build_store"));
    }

    private void holdsTheSettingWhile(String blocking, Map<String, Object> input) throws Exception {
        try (ExecutorService admin = Executors.newSingleThreadExecutor(); Connection held = dataSource.getConnection()) {
            Future<Integer> saving;
            held.setAutoCommit(false);
            try {
                execute(held, blocking);
                saving = admin.submit(() -> save(input).extract().statusCode());
                waitUntilTheSaveIsStopped();
                SQLException busy = assertThrows(SQLException.class,
                        () -> sql("SELECT id FROM build_store_selection FOR UPDATE NOWAIT"));
                assertEquals(LOCK_NOT_AVAILABLE, busy.getSQLState());
            } finally {
                held.rollback();
                held.setAutoCommit(true);
            }
            assertEquals(200, saving.get());
        }
    }

    private void waitUntilTheSaveIsStopped() throws SQLException, InterruptedException {
        Instant end = Instant.now().plusSeconds(LIMIT_SECONDS);
        while (rows("SELECT pid FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'"
                + " AND query LIKE '%build_store%'").isEmpty()) {
            assertTrue(Instant.now().isBefore(end), "the save did not reach the row that the test holds");
            Thread.sleep(50);
        }
    }

    private static void execute(Connection c, String statement) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(statement)) {
            ps.executeUpdate();
        }
    }
}
