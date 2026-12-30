package dev.codespire.orchestrator.dlq;

import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DlqStorageTest {
    private static final String REVIEW = "TEST-dlq-metadata";
    private static final String VALUE = """
            {"type":"FollowUpPosted","reviewId":"TEST-dlq-metadata","threadRef":{"value":"TEST-child"},
             "commentId":"TEST-comment","body":"TEST-private-雪"}
            """;
    private final UUID id = UUID.randomUUID();

    @Inject DataSource dataSource;
    @Inject DlqRepository repository;
    @Inject DlqPayloadMigration migration;
    @Inject EncryptionService encryption;

    @AfterEach
    void clean() throws SQLException {
        execute("DELETE FROM dlq_entry WHERE id = ?", id);
        execute("DELETE FROM review_thread WHERE review_id = ?", REVIEW);
    }

    @Test
    void pendingReceiptUsesOnlyIdentifiersAndTheConversationRoot() throws SQLException {
        execute("""
                INSERT INTO review_thread (review_id, thread_ref, root_ref, is_ours)
                VALUES (?, 'TEST-child', 'TEST-root', TRUE)
                """, REVIEW);
        repository.record(new DlqRepository.Input(id, "TEST-key", "TEST-reason", VALUE));
        assertEncrypted();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement("""
                     SELECT d.review_id, COALESCE(t.root_ref, d.thread_ref), d.comment_id
                     FROM dlq_entry d
                     LEFT JOIN review_thread t ON t.review_id = d.review_id AND t.thread_ref = d.thread_ref
                     WHERE d.message_type = 'FollowUpPosted' AND d.status = 'pending' AND d.id = ?
                     """)) {
            query.setObject(1, id);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(REVIEW, rows.getString(1));
                assertEquals("TEST-root", rows.getString(2));
                assertEquals("TEST-comment", rows.getString(3));
                assertFalse(rows.next());
            }
        }
        DlqEntry entry = repository.get(id).orElseThrow();
        assertEquals(VALUE, entry.payload());
        assertEquals("cs.results", entry.originalTopic());
        assertTrue(repository.list(true).contains(entry));
    }

    private void assertEncrypted() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT payload_encrypted, payload, row_to_json(d)::text FROM dlq_entry d WHERE id = ?")) {
            query.setObject(1, id);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertTrue(rows.getBoolean(1));
                assertEquals(VALUE, encryption.decryptString(rows.getString(2), "dlq-entry:" + id + ":payload"));
                assertFalse(rows.getString(3).contains("TEST-private"));
            }
        }
    }

    @Test
    void previousReleaseInsertAfterStartupIsEncryptedOnTheNextSweep() throws SQLException {
        execute("""
                INSERT INTO dlq_entry (id, original_topic, message_type, payload)
                VALUES (?, 'cs.results', 'FollowUpPosted', '%s')
                """.formatted(VALUE), id);
        assertThrows(IllegalStateException.class, () -> repository.get(id));
        migration.sweepLateWrites();
        assertEncrypted();
        assertEquals(VALUE, repository.get(id).orElseThrow().payload());
    }

    @Test
    void unexpectedLegacyRowsCannotBeRead() throws SQLException {
        execute("""
                INSERT INTO dlq_entry (id, original_topic, payload, payload_encrypted)
                VALUES (?, 'cs.commands', 'VEVTVC1vbGQ=', FALSE)
                """, id);
        assertThrows(IllegalStateException.class, () -> repository.get(id));
        assertEquals("[Awaiting encryption]", repository.list(false).stream()
                .filter(entry -> entry.id().equals(id.toString())).findFirst().orElseThrow().payload());
    }

    private void execute(String sql, Object parameter) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, parameter);
            statement.executeUpdate();
        }
    }
}
