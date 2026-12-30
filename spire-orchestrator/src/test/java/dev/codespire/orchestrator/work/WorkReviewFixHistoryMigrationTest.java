package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkReviewFixHistoryMigrationTest {
    @Inject DataSource dataSource;

    @Test
    void upgradePreservesFindingsAndHeadUniquenessAcrossKinds() throws SQLException {
        String schema = "test_rounds_" + UUID.randomUUID().toString().replace("-", "");
        migrate(schema, "155");
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            String previous = c.getSchema();
            try {
                c.setSchema(schema);
                st.executeUpdate("""
                        INSERT INTO work_review_fix(fix_id,work_item_id,generation,pr_number,review_id,reviewed_head,
                                                    state,target_count,targets,left_targets,fixed_head,still_open)
                        VALUES (gen_random_uuid(),'TEST-item',1,901,'TEST-review','TEST-base',
                                'done',2,'TEST-cipher','TEST-left','TEST-push',1)
                        """);
                migrate(schema, "164");
                migrate(schema, "185");
                migrate(schema, "189");
                migrate(schema, "192");
                migrate(schema, "197");
                // V193 belongs to the released checks-wait migration.
                try (ResultSet rs = st.executeQuery("""
                        SELECT script FROM flyway_schema_history
                         WHERE success AND version IN ('194','195','196','197') ORDER BY installed_rank
                        """)) {
                    for (String script : java.util.List.of("V194__park_review_publication.sql",
                            "V195__push_again_changes.sql", "V196__superseded_review_fixes.sql",
                            "V197__unpublished_attempt.sql")) {
                        assertTrue(rs.next(), script);
                        assertEquals(script, rs.getString(1));
                    }
                    assertFalse(rs.next());
                }
                verifyHistory(st);
                assertEquals("23514", assertThrows(SQLException.class,
                        () -> st.executeUpdate("UPDATE work_review_fix SET superseded=true WHERE state='done'")).getSQLState());
                String replacement = """
                        INSERT INTO work_review_fix(fix_id,work_item_id,generation,pr_number,review_id,reviewed_head,
                                                    state,target_count,targets,target_kind)
                        VALUES (gen_random_uuid(),'TEST-item',1,901,'TEST-review','TEST-base','fixing',1,'TEST-cipher','checks')
                        """;
                assertEquals("23505", assertThrows(SQLException.class, () -> st.executeUpdate(replacement)).getSQLState());
                assertEquals(1, st.executeUpdate("UPDATE work_review_fix SET state='handed',fixed_head=NULL,superseded=true WHERE NOT superseded"));
                assertEquals(1, st.executeUpdate(replacement));
                migrate(schema, "213");
                // A pre-upgrade mixed batch has kind checks and a base pin.
                assertEquals(1, st.executeUpdate("UPDATE work_review_fix SET base_branch='main',base_tip=repeat('a',40) WHERE target_kind='checks'"));
                migrate(schema, "214");
                try (ResultSet rs = st.executeQuery("SELECT target_kind FROM work_review_fix WHERE repairs_conflict")) {
                    assertTrue(rs.next());
                    assertEquals("checks", rs.getString(1));
                    assertFalse(rs.next());
                }
                assertEquals("23505", assertThrows(SQLException.class, () -> st.executeUpdate(replacement)).getSQLState());
            } finally {
                c.setSchema(previous);
                st.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private void verifyHistory(Statement st) throws SQLException {
        try (ResultSet rs = st.executeQuery("""
                SELECT target_kind, still_open, target_count FROM work_review_fix
                 WHERE state='done' AND fixed_head='TEST-push' AND targets='TEST-cipher' AND left_targets='TEST-left'
                """)) {
            assertTrue(rs.next());
            assertEquals("findings", rs.getString(1));
            assertEquals(1, rs.getInt(2));
            assertEquals(2, rs.getInt(3));
            assertFalse(rs.next());
        }
    }

    private void migrate(String schema, String target) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target(target).load().migrate();
    }
}
