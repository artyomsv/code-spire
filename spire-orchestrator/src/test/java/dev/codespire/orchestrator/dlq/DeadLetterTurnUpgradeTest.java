package dev.codespire.orchestrator.dlq;

import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DeadLetterTurnUpgradeTest {
    private static final String REVIEW = "review::TEST-DLQ/TEST-REPO#1";
    private static final String PENDING = """
              {"type":"FollowUpPosted", "reviewId":"%s","threadRef":{"value":"TEST-child"},
             "commentId":"TEST-pending","body":"TEST-private-雪 café"}  \s
            """.formatted(REVIEW);
    private static final UUID CONTROL = new UUID(0, 6);

    @Inject DataSource dataSource;
    @Inject DlqPayloads payloads;
    @ConfigProperty(name = "quarkus.datasource.jdbc.url") String url;
    @ConfigProperty(name = "quarkus.datasource.username") String username;
    @ConfigProperty(name = "quarkus.datasource.password") String password;

    private final PGSimpleDataSource isolated = new PGSimpleDataSource();
    private final DlqRepository repository = new DlqRepository();

    @Test
    void onlyThePendingFollowUpGetsAReceiptUnderItsConversationRoot() throws SQLException {
        String schema = "test_dlq_turn_" + UUID.randomUUID().toString().replace("-", "");
        FluentConfiguration upgrade = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema);
        try {
            // Seed after V111 so the child itself has no receipt from the linked-answer backfill.
            upgrade.target("111").load().migrate();
            isolated.setUrl(url);
            isolated.setUser(username);
            isolated.setPassword(password);
            isolated.setCurrentSchema(schema);
            repository.dataSource = isolated;
            repository.payloads = payloads;
            try (Connection connection = isolated.getConnection()) {
                seed(connection);
                upgrade.target("112").load().migrate();
                assertOnlyPendingReceipt(connection);
                Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();
                assertOnlyPendingReceipt(connection);
                assertLegacyFormat(connection);
                interruptAndRestart(connection);
                assertOnlyPendingReceipt(connection);
            }
        } finally {
            upgrade.cleanDisabled(false).load().clean();
        }
    }

    private static void seed(Connection connection) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO review_thread (review_id, thread_ref, root_ref, is_ours)
                VALUES (?, 'TEST-root', NULL, TRUE), (?, 'TEST-child', 'TEST-root', TRUE)
                """)) {
            insert.setString(1, REVIEW);
            insert.setString(2, REVIEW);
            insert.executeUpdate();
        }
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO dlq_entry (id, message_type, original_topic, status, payload, kafka_key, reason,
                                       created_at, updated_at)
                VALUES (?, 'FollowUpPosted', 'cs.results', ?, ?, 'TEST-key', 'TEST-reason',
                        '2025-01-01 01:00:00Z', '2025-01-02 02:00:00Z')
                """)) {
            seedRow(insert, 1, new Seed("pending", PENDING));
            seedRow(insert, 2, new Seed("replayed", PENDING.replace("TEST-pending", "TEST-replayed")));
            seedRow(insert, 3, new Seed("discarded", """
                    {"threadRef":42,"commentId":"TEST-partial","body":"TEST-private-partial"}
                    """));
            seedRow(insert, 4, new Seed("pending", "TEST-private-invalid-json"));
            seedRow(insert, 5, new Seed("discarded", PENDING.replace("TEST-pending", "TEST-discarded")));
        }
    }

    private record Seed(String status, String value) {}

    private static void seedRow(PreparedStatement insert, int index, Seed seed) throws SQLException {
        insert.setObject(1, new UUID(0, index));
        insert.setString(2, seed.status());
        insert.setString(3, seed.value());
        insert.executeUpdate();
    }

    private void interruptAndRestart(Connection connection) throws SQLException {
        repository.record(new DlqRepository.Input(CONTROL, "TEST-key", "TEST-reason",
                PENDING.replace("TEST-pending", "TEST-new")));
        List<Row> before = snapshot(connection);
        try (Statement sql = connection.createStatement()) {
            // The fourth update fails after the third has succeeded in the same transaction.
            sql.execute("""
                    ALTER TABLE dlq_entry ADD CONSTRAINT test_interrupt
                    CHECK (id <> '00000000-0000-0000-0000-000000000004' OR NOT payload_encrypted)
                    """);
            IllegalStateException failure = assertThrows(IllegalStateException.class, () -> migration().migrate(2));
            assertNull(failure.getCause());
            assertTrue(failure.getMessage().contains(new UUID(0, 4).toString()));
            assertTrue(failure.getMessage().contains("PSQLException SQLState 23514"));
            assertFalse(failure.getMessage().contains("TEST-private"));
            sql.execute("ALTER TABLE dlq_entry DROP CONSTRAINT test_interrupt");
        }
        List<Row> interrupted = snapshot(connection);
        assertEncrypted(before.subList(0, 2), interrupted.subList(0, 2));
        assertEquals(before.subList(2, 6), interrupted.subList(2, 6));
        migration().migrate(2);
        List<Row> done = snapshot(connection);
        assertEquals(interrupted.subList(0, 2), done.subList(0, 2));
        assertEncrypted(before.subList(0, 5), done.subList(0, 5));
        assertEquals(before.getLast(), done.getLast());
        migration().migrate(2);
        assertEquals(done, snapshot(connection));
        assertIdentifiers(connection);
        assertPartialIdentifiers(connection);
        assertReplay();
    }

    private DlqPayloadMigration migration() {
        DlqPayloadMigration migration = new DlqPayloadMigration();
        migration.dataSource = isolated;
        migration.payloads = payloads;
        return migration;
    }

    private record Row(UUID id, String metadata, String payload, boolean encrypted, String wholeRow) {}

    private static List<Row> snapshot(Connection connection) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet rows = query.executeQuery("""
                     SELECT id, jsonb_build_array(id, kafka_key, message_type, original_topic, reason,
                            status, created_at, updated_at)::text, payload, payload_encrypted, row_to_json(d)::text
                       FROM dlq_entry d ORDER BY id
                     """)) {
            List<Row> result = new ArrayList<>();
            while (rows.next()) {
                result.add(new Row(rows.getObject(1, UUID.class), rows.getString(2), rows.getString(3),
                        rows.getBoolean(4), rows.getString(5)));
            }
            return result;
        }
    }

    private void assertEncrypted(List<Row> before, List<Row> after) {
        assertEquals(before.size(), after.size());
        for (int i = 0; i < before.size(); i++) {
            Row row = after.get(i);
            assertTrue(row.encrypted());
            assertEquals(before.get(i).metadata(), row.metadata());
            assertFalse(row.wholeRow().contains("TEST-private"));
            assertEquals(before.get(i).payload(), payloads.open(row.id(), row.payload()));
        }
    }

    private static void assertIdentifiers(Connection connection) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet rows = query.executeQuery("""
                     SELECT d.review_id, COALESCE(t.root_ref, d.thread_ref), d.comment_id
                     FROM dlq_entry d
                     LEFT JOIN review_thread t ON t.review_id = d.review_id AND t.thread_ref = d.thread_ref
                     WHERE d.message_type = 'FollowUpPosted' AND d.status = 'pending'
                       AND d.review_id IS NOT NULL AND d.thread_ref IS NOT NULL AND d.comment_id IS NOT NULL
                     ORDER BY d.id
                     """)) {
            for (String comment : List.of("TEST-pending", "TEST-new")) {
                assertTrue(rows.next());
                assertEquals(REVIEW, rows.getString(1));
                assertEquals("TEST-root", rows.getString(2));
                assertEquals(comment, rows.getString(3));
            }
            assertFalse(rows.next());
        }
    }

    private static void assertPartialIdentifiers(Connection connection) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet rows = query.executeQuery("""
                     SELECT status, review_id, thread_ref, comment_id FROM dlq_entry ORDER BY id
                     """)) {
            assertTrue(rows.next());
            assertTrue(rows.next());
            assertEquals("TEST-replayed", rows.getString(4));
            assertTrue(rows.next());
            assertEquals("discarded", rows.getString(1));
            assertNull(rows.getString(2));
            assertNull(rows.getString(3));
            assertEquals("TEST-partial", rows.getString(4));
            assertTrue(rows.next());
            assertNull(rows.getString(2));
            assertNull(rows.getString(3));
            assertNull(rows.getString(4));
        }
    }

    private void assertReplay() {
        List<byte[]> published = new ArrayList<>();
        DlqResource resource = new DlqResource();
        resource.repository = repository;
        resource.attention = new AttentionBroadcaster() {
            @Override public void refresh() {}
        };
        resource.replayProducer = new DlqReplayProducer() {
            @Override public void publish(String topic, String key, String payload) {
                assertEquals("cs.results", topic);
                assertEquals("TEST-key", key);
                published.add(payload.getBytes(UTF_8));
            }
        };
        assertEquals("replayed", resource.replay(new UUID(0, 1).toString()).status());
        assertEquals(1, published.size());
        assertArrayEquals(PENDING.getBytes(UTF_8), published.getFirst());
    }

    private static void assertLegacyFormat(Connection connection) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet rows = query.executeQuery("""
                     SELECT count(*) FROM dlq_entry
                     WHERE payload_encrypted IS FALSE
                       AND review_id IS NULL AND thread_ref IS NULL AND comment_id IS NULL
                     """)) {
            assertTrue(rows.next());
            assertEquals(5, rows.getInt(1));
        }
    }

    private static void assertOnlyPendingReceipt(Connection connection) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet rows = query.executeQuery("SELECT review_id, thread_ref, comment_id FROM review_thread_turn")) {
            assertTrue(rows.next(), "Missing pending follow-up receipt");
            assertEquals(REVIEW, rows.getString("review_id"));
            assertEquals("TEST-root", rows.getString("thread_ref"));
            assertEquals("TEST-pending", rows.getString("comment_id"));
            assertFalse(rows.next(), "Unexpected additional receipt");
        }
    }
}
