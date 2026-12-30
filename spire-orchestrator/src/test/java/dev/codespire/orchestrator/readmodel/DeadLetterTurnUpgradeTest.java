package dev.codespire.orchestrator.readmodel;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DeadLetterTurnUpgradeTest {

    private static final String REVIEW = "review::TEST-DLQ/TEST-REPO#1";

    @Inject
    DataSource dataSource;

    @Test
    void onlyThePendingFollowUpGetsAReceiptUnderItsConversationRoot() throws SQLException {
        String schema = "test_dlq_turn_" + UUID.randomUUID().toString().replace("-", "");
        var upgrade = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema);
        try {
            // Seed after V111 so the child itself has no receipt from the linked-answer backfill.
            upgrade.target("111").load().migrate();
            try (Connection connection = dataSource.getConnection()) {
                String previous = connection.getSchema();
                try {
                    connection.setSchema(schema);
                    seed(connection);

                    upgrade.target("112").load().migrate();
                    assertOnlyPendingReceipt(connection);

                    Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();
                    assertOnlyPendingReceipt(connection);
                    assertLegacyFormat(connection);
                } finally {
                    connection.setSchema(previous);
                }
            }
        } finally {
            upgrade.cleanDisabled(false).load().clean();
        }
    }

    private static void assertLegacyFormat(Connection connection) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet rows = query.executeQuery("""
                     SELECT count(*) FROM dlq_entry
                     WHERE payload_encrypted IS FALSE
                       AND review_id IS NULL AND thread_ref IS NULL AND comment_id IS NULL
                     """)) {
            assertTrue(rows.next());
            assertEquals(4, rows.getInt(1));
        }
    }

    private static void seed(Connection connection) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO review_thread (review_id, thread_ref, root_ref, is_ours)
                VALUES (?, 'TEST-root', NULL, TRUE), (?, 'TEST-child', 'TEST-root', TRUE)
                """)) {
            insert.setString(1, REVIEW);
            insert.setString(2, REVIEW);
            insert.executeUpdate();
        }
        try (var insert = connection.prepareStatement("""
                INSERT INTO dlq_entry (id, message_type, original_topic, status, payload)
                VALUES (gen_random_uuid(), 'FollowUpPosted', 'cs.results', ?, ?)
                """)) {
            for (String status : new String[] {"pending", "replayed", "discarded"}) {
                insert.setString(1, status);
                insert.setString(2, """
                        {"type":"FollowUpPosted","reviewId":"%s","threadRef":{"value":"TEST-child"},"commentId":"TEST-%s"}
                        """.formatted(REVIEW, status));
                insert.executeUpdate();
            }
            insert.setString(1, "pending");
            insert.setString(2, "TEST-invalid-json");
            insert.executeUpdate();
        }
    }

    private static void assertOnlyPendingReceipt(Connection connection) throws SQLException {
        try (var query = connection.createStatement();
             var rows = query.executeQuery("SELECT review_id, thread_ref, comment_id FROM review_thread_turn")) {
            assertTrue(rows.next(), "Missing pending follow-up receipt");
            assertEquals(REVIEW, rows.getString("review_id"));
            assertEquals("TEST-root", rows.getString("thread_ref"));
            assertEquals("TEST-pending", rows.getString("comment_id"));
            assertFalse(rows.next(), "Unexpected additional receipt");
        }
    }
}
