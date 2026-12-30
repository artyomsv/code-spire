package dev.codespire.orchestrator.dlq;

import dev.codespire.orchestrator.dlq.DlqRepository.Input;
import dev.codespire.orchestrator.dlq.DlqDelivery.Content;
import dev.codespire.orchestrator.dlq.DlqDelivery.Coordinates;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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
        try (Connection connection = dataSource.getConnection();
             PreparedStatement delete = connection.prepareStatement("DELETE FROM dlq_entry WHERE kafka_key = ?")) {
            delete.setString(1, key);
            delete.executeUpdate();
        }
    }

    @Test void postgresRejectsEmbeddedZeroInReasonAndTheNextRecordIsStored() {
        assertRejectedThenStored("TEST-secret", "TEST-private\0header");
    }

    @Test void postgresRejectsNullPayloadAndTheNextRecordIsStored() {
        assertRejectedThenStored(null, "TEST-private-header");
    }

    private DlqConsumer recordingConsumer(List<Input> attempts, int lostResponses) {
        DlqConsumer subject = new DlqConsumer();
        subject.repository = new DlqRepository() {
            @Override public void record(Input entry) {
                attempts.add(entry);
                DlqRepositoryTest.this.repository.record(entry);
                if (attempts.size() <= lostResponses) {
                    throw new IllegalStateException(new SQLException("TEST-secret", "08006"));
                }
            }
        };
        return subject;
    }

    private void assertRejectedThenStored(String payload, String reason) {
        List<Input> attempts = new ArrayList<>();
        DlqConsumer subject = recordingConsumer(attempts, 0);
        subject.retryWait = millis -> fail("Rejected content must not retry");
        String state = payload == null ? "23502" : "22021";
        String expected = "Dropping dead letter because PostgreSQL rejected its content "
                + "topic=cs.dlq partition=0 offset=" + offset
                + " exception=org.postgresql.util.PSQLException SQLSTATE=" + state;
        assertDiagnostic(expected, () -> {
            DlqDelivery.deliver(subject, new Coordinates("cs.dlq", 0, offset),
                    new Content(key, payload, reason));
            assertEquals(1, attempts.size());
            assertEquals(payload, attempts.getFirst().payload());
            assertTrue(entries().isEmpty());

            DlqDelivery.deliver(subject, new Coordinates("cs.dlq", 0, offset + 1), new Content(key));
            assertEquals(2, attempts.size());
            List<DlqEntry> stored = entries();
            assertEquals(1, stored.size());
            assertEquals(DlqDelivery.PAYLOAD, stored.getFirst().payload());
            assertEquals("pending", stored.getFirst().status());
        });
    }

    @Test void lostCommitResponsesWarnOnceAndRetryWithoutReplacingTheRow() throws SQLException {
        List<Input> attempts = new ArrayList<>();
        DlqConsumer subject = recordingConsumer(attempts, 2);
        List<DlqEntry> committed = new ArrayList<>();
        subject.retryWait = millis -> {
            assertTrue(attempts.size() <= 2);
            committed.addAll(entries());
            assertEquals(attempts.size(), committed.size());
            assertEquals("pending", committed.getFirst().status());
        };

        String expected = "Dead-letter storage failed, retrying locally topic=cs.dlq partition=0 offset="
                + offset + " exception=java.sql.SQLException SQLSTATE=08006";
        assertDiagnostic(expected,
                () -> DlqDelivery.deliver(subject, new Coordinates("cs.dlq", 0, offset), new Content(key)));
        assertEquals(3, attempts.size());
        assertSame(attempts.getFirst(), attempts.getLast());
        assertEquals(2, committed.size());
        assertEquals(committed.getFirst(), committed.getLast());
        assertEquals(List.of(committed.getFirst()), entries());
        assertDuplicateUnchanged(committed.getFirst());
    }

    private static void assertDiagnostic(String expected, Runnable exercise) {
        List<LogRecord> lines = new ArrayList<>();
        Logger logger = Logger.getLogger(DlqConsumer.class.getName());
        Handler capture = new Handler() {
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
        LogRecord diagnostic = lines.getFirst();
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
        assertInstanceOf(DlqRepository.Replay.Replayed.class, repository.replay(id, new DlqReplayProducer() {
            @Override public void publish(String topic, String kafkaKey, String payload) {
                assertEquals("cs.results", topic);
                assertEquals(key, kafkaKey);
                assertEquals(DlqDelivery.PAYLOAD, payload);
            }
        }));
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
        repository.record(new Input(id, "TEST-other", "other", "{}"));
        assertEquals(List.of(original), entries());
        assertEquals(updated, updatedAt(id));
    }

    private Instant updatedAt(UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement("SELECT updated_at FROM dlq_entry WHERE id = ?")) {
            query.setObject(1, id);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getTimestamp(1).toInstant();
            }
        }
    }
}
