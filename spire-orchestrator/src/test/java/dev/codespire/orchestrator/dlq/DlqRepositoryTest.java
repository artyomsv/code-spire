package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.orchestrator.dlq.DlqDelivery.Content;
import dev.codespire.orchestrator.dlq.DlqDelivery.Coordinates;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class DlqRepositoryTest {
    @Inject DlqConsumer consumer;
    @Inject DlqRepository repository;
    @Inject DataSource dataSource;

    private final String key = "TEST-dlq-" + UUID.randomUUID();
    private final long offset = ThreadLocalRandom.current().nextLong(1L << 40, 1L << 41);

    @AfterEach void cleanup() throws SQLException {
        try (var connection = dataSource.getConnection();
             var delete = connection.prepareStatement("DELETE FROM dlq_entry WHERE kafka_key = ?")) {
            delete.setString(1, key);
            delete.executeUpdate();
        }
    }

    @Test void postgresRejectsEmbeddedZeroAndTheNextRecordIsStored() {
        assertRejectedThenStored("TEST-secret\0TEST-payload");
    }

    @Test void postgresRejectsNullPayloadAndTheNextRecordIsStored() {
        assertRejectedThenStored(null);
    }

    private void assertRejectedThenStored(String payload) {
        var attempts = new ArrayList<DlqInsert>();
        var subject = new DlqConsumer();
        subject.mapper = new ObjectMapper();
        subject.retryWait = millis -> fail("Rejected content must not retry");
        subject.repository = new DlqRepository() {
            @Override public void record(DlqInsert entry) {
                attempts.add(entry);
                DlqRepositoryTest.this.repository.record(entry);
            }
        };

        assertDiagnostic("Dropping dead letter because PostgreSQL rejected its content", () -> {
            DlqDelivery.deliver(subject, new Coordinates("cs.dlq", 0, offset), new Content(key, payload, "TEST-private-header"));
            assertEquals(1, attempts.size());
            assertEquals(payload, attempts.getFirst().payload());
            assertTrue(entries().isEmpty());

            DlqDelivery.deliver(subject, new Coordinates("cs.dlq", 0, offset + 1), new Content(key));
            assertEquals(2, attempts.size());
            var stored = entries();
            assertEquals(1, stored.size());
            assertEquals(DlqDelivery.PAYLOAD, stored.getFirst().payload());
            assertEquals("pending", stored.getFirst().status());
        });
    }

    @Test void lostCommitResponseRetriesWithoutReplacingTheRow() throws SQLException {
        var subject = new DlqConsumer();
        subject.mapper = new ObjectMapper();
        var attempts = new ArrayList<DlqInsert>();
        subject.repository = new DlqRepository() {
            @Override public void record(DlqInsert entry) {
                attempts.add(entry);
                DlqRepositoryTest.this.repository.record(entry);
                if (attempts.size() == 1) {
                    throw new IllegalStateException(new SQLException("TEST-secret", "08006"));
                }
            }
        };
        var committed = new ArrayList<DlqEntry>();
        subject.retryWait = millis -> {
            assertEquals(1, attempts.size());
            committed.addAll(entries());
            assertEquals(1, committed.size());
            assertEquals("pending", committed.getFirst().status());
        };

        assertDiagnostic("Dead-letter storage failed, retrying locally",
                () -> DlqDelivery.deliver(subject, new Coordinates("cs.dlq", 0, offset), new Content(key)));
        assertEquals(2, attempts.size());
        assertSame(attempts.getFirst(), attempts.getLast());
        assertEquals(committed, entries());
        assertDuplicateUnchanged(committed.getFirst());
    }

    private static void assertDiagnostic(String expected, Runnable exercise) {
        var lines = new ArrayList<LogRecord>();
        var logger = Logger.getLogger(DlqConsumer.class.getName());
        var capture = new Handler() {
            @Override public void publish(LogRecord line) { lines.add(line); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(capture);
        try {
            exercise.run();
        } finally {
            logger.removeHandler(capture);
        }
        assertEquals(1, lines.size());
        var diagnostic = lines.getFirst();
        assertEquals(expected, diagnostic.getMessage());
        assertNull(diagnostic.getThrown());
        assertTrue(diagnostic.getParameters() == null || diagnostic.getParameters().length == 0);
    }

    @Test void redeliveryAfterCommitKeepsOnePendingEntry() throws SQLException {
        deliver();
        assertEquals(1, entries().size());
        DlqEntry first = entries().getFirst();
        assertEquals(new DlqEntry(first.id(), key, "ReviewGenerated", "cs.results", "último",
                DlqDelivery.PAYLOAD, "pending", first.createdAt()), first);
        assertDuplicateUnchanged(first);

        DlqDelivery.deliver(consumer, new Coordinates("cs.dlq", 0, offset + 1), new Content(key));
        DlqDelivery.deliver(consumer, new Coordinates("cs.dlq", 1, offset), new Content(key));
        assertEquals(3, entries().size());
    }

    @Test void redeliveryKeepsReplay() throws SQLException {
        deliver();
        UUID id = UUID.fromString(entries().getFirst().id());
        assertTrue(repository.markReplayed(id));
        DlqEntry replayed = repository.get(id).orElseThrow();
        assertEquals("replayed", replayed.status());
        assertDuplicateUnchanged(replayed);
    }

    @Test void redeliveryKeepsDiscard() throws SQLException {
        deliver();
        UUID id = UUID.fromString(entries().getFirst().id());
        assertTrue(repository.markDiscarded(id));
        DlqEntry discarded = repository.get(id).orElseThrow();
        assertEquals("discarded", discarded.status());
        assertDuplicateUnchanged(discarded);
    }

    private void deliver() {
        DlqDelivery.deliver(consumer, new Coordinates("cs.dlq", 0, offset), new Content(key));
    }

    private List<DlqEntry> entries() {
        return repository.list(false).stream().filter(entry -> key.equals(entry.kafkaKey())).toList();
    }

    private void assertDuplicateUnchanged(DlqEntry original) throws SQLException {
        UUID id = UUID.fromString(original.id());
        Instant updated = updatedAt(id);
        deliver();
        // Exercise the conflict directly too: the consumer catches storage exceptions.
        repository.record(new DlqInsert(id, "TEST-other", "FetchDiff", "cs.commands", "other", "{}"));
        assertEquals(List.of(original), entries());
        assertEquals(updated, updatedAt(id));
    }

    private Instant updatedAt(UUID id) throws SQLException {
        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement("SELECT updated_at FROM dlq_entry WHERE id = ?")) {
            query.setObject(1, id);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getTimestamp(1).toInstant();
            }
        }
    }
}
