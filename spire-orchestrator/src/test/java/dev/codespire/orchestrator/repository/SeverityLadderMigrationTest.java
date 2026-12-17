package dev.codespire.orchestrator.repository;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V146 on a populated database, in a private schema: what becomes of the round limit and of each Major threshold. */
@QuarkusTest
class SeverityLadderMigrationTest {

    @Inject DataSource dataSource;

    @Test
    void aDeploymentWithNoLimitGetsRoundFourAndTheOldDefaultMoves() throws SQLException {
        assertEquals(new SeverityLadder(2, 4, false), migrated(null, 3));
    }

    /** A threshold a person chose stays; only the old default moves. */
    @Test
    void aChosenMajorThresholdStays() throws SQLException {
        assertEquals(new SeverityLadder(5, 4, false), migrated("8", 5));
        assertEquals(new SeverityLadder(0, 4, false), migrated("8", 0));
    }

    @Test
    void aLimitThatWasOffStaysNever() throws SQLException {
        assertEquals(new SeverityLadder(2, 0, false), migrated("0", 3));
    }

    private SeverityLadder migrated(String roundLimit, int majorBlocksFrom) throws SQLException {
        String schema = "test_severity_ladder_" + UUID.randomUUID().toString().replace("-", "");
        migrate(schema, "145");
        try (Connection c = dataSource.getConnection()) {
            String previous = c.getSchema();
            try {
                c.setSchema(schema);
                insertRepository(c, majorBlocksFrom);
                insertLimit(c, roundLimit);
                migrate(schema, "146");
                return ladder(c);
            } finally {
                c.setSchema(previous);
                try (Statement st = c.createStatement()) {
                    st.execute("DROP SCHEMA " + schema + " CASCADE");
                }
            }
        }
    }

    private void migrate(String schema, String target) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target(target).load().migrate();
    }

    private static void insertRepository(Connection c, int majorBlocksFrom) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug,"
                + " major_blocks_from_round) VALUES (?, 'github', 'https://TEST-forge.example.test', 'TEST-ws', 'TEST-repo', ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setInt(2, majorBlocksFrom);
            ps.executeUpdate();
        }
    }

    private static void insertLimit(Connection c, String roundLimit) throws SQLException {
        if (roundLimit == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO app_setting (key, value) VALUES ('review.round-limit', ?)")) {
            ps.setString(1, roundLimit);
            ps.executeUpdate();
        }
    }

    private static SeverityLadder ladder(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            try (ResultSet setting = st.executeQuery("SELECT 1 FROM app_setting WHERE key = 'review.round-limit'")) {
                assertFalse(setting.next(), "the setting is gone");
            }
            try (ResultSet row = st.executeQuery(
                    "SELECT major_blocks_from_round, blockers_from_round, documents_may_block FROM repository")) {
                assertTrue(row.next());
                return new SeverityLadder(row.getInt(1), row.getInt(2), row.getBoolean(3));
            }
        }
    }
}
