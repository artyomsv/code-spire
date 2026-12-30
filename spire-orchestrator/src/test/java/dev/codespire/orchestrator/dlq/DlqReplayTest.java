package dev.codespire.orchestrator.dlq;

import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DlqReplayTest {
    @Inject DataSource dataSource;
    @Inject DlqPayloads payloads;
    @ConfigProperty(name = "quarkus.datasource.jdbc.url") String url;
    @ConfigProperty(name = "quarkus.datasource.username") String username;
    @ConfigProperty(name = "quarkus.datasource.password") String password;

    private record Pending(int count, Instant newest) {}

    private final String schema = "test_replay_" + UUID.randomUUID().toString().replace("-", "");
    private final UUID id = UUID.randomUUID();
    private final DlqRepository repository = new DlqRepository();
    private final DlqResource resource = new DlqResource();
    private final List<Pending> refreshes = new ArrayList<>();
    private final AtomicInteger sends = new AtomicInteger();

    @BeforeEach
    void setup() throws SQLException {
        // Isolate the queue so zero pending is meaningful even alongside unrelated fixtures.
        try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
            sql.execute("CREATE TABLE " + schema + ".dlq_entry (LIKE dlq_entry INCLUDING ALL)");
        }
        PGSimpleDataSource isolated = new PGSimpleDataSource();
        isolated.setUrl(url);
        isolated.setUser(username);
        isolated.setPassword(password);
        isolated.setCurrentSchema(schema);
        isolated.setApplicationName(schema);
        repository.dataSource = isolated;
        repository.payloads = payloads;
        resource.repository = repository;
        resource.attention = new AttentionBroadcaster() {
            @Override public void refresh() {
                refreshes.add(pending());
            }
        };
        repository.record(new DlqRepository.Input(id, "TEST-key", "TEST-reason", "TEST-value"));
    }

    @AfterEach
    void clean() throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void overlappingReplayWaitsForConfirmationThenSeesConflict() throws Exception {
        String stored = ciphertext(id);
        CountDownLatch publishing = new CountDownLatch(1);
        CountDownLatch confirm = new CountDownLatch(1);
        resource.replayProducer = new DlqReplayProducer() {
            @Override public void publish(String topic, String key, String payload) {
                sends.incrementAndGet();
                publishing.countDown();
                try {
                    assertTrue(confirm.await(20, SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> resource.replay(id.toString()));
            try {
                assertTrue(publishing.await(10, SECONDS));
                var second = workers.submit(() -> assertReplayError(id, 409));
                await().atMost(10, SECONDS).until(this::waitingForLock);
                assertEquals("pending", repository.get(id).orElseThrow().status());
                assertEquals(1, sends.get());
                confirm.countDown();
                DlqEntry result = first.get(10, SECONDS);
                assertEquals("replayed", result.status());
                assertEquals(repository.get(id).orElseThrow(), result);
                second.get(10, SECONDS);
            } finally {
                confirm.countDown();
            }
        }
        assertReplayError(id, 409);
        assertEquals(1, sends.get());
        assertEquals(stored, ciphertext(id));
        assertEquals(List.of(new Pending(0, null)), refreshes);
    }

    @Test
    void failedSendLeavesPendingAndRetryAndDiscardRefreshAfterCommit() throws SQLException {
        UUID older = UUID.randomUUID();
        repository.record(new DlqRepository.Input(older, "TEST-key", "TEST-reason", "TEST-old"));
        execute("UPDATE dlq_entry SET created_at = '2000-01-01 00:00:00+00' WHERE id = ?", older);
        String stored = ciphertext(id);
        String retained = ciphertext(older);
        Pending both = new Pending(2, repository.get(id).orElseThrow().createdAt());
        assertEquals(both, pending());
        resource.replayProducer = new DlqReplayProducer() {
            @Override public void publish(String topic, String key, String payload) {
                if (sends.incrementAndGet() == 1) {
                    throw new IllegalArgumentException(key + payload);
                }
            }
        };
        assertReplayError(UUID.randomUUID(), 404);
        var failure = assertThrows(IllegalStateException.class, () -> resource.replay(id.toString()));
        assertEquals("Failed to publish dead-letter entry " + id, failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(both, pending());
        assertEquals("pending", repository.get(id).orElseThrow().status());
        assertTrue(refreshes.isEmpty());

        assertEquals("replayed", resource.replay(id.toString()).status());
        assertEquals(stored, ciphertext(id));
        assertEquals(204, resource.discard(older.toString()).getStatus());
        assertEquals("discarded", repository.get(older).orElseThrow().status());
        assertEquals(retained, ciphertext(older));
        assertEquals(List.of(new Pending(1, Instant.parse("2000-01-01T00:00:00Z")), new Pending(0, null)), refreshes);

        // A terminal row must return conflict even if its payload cannot be opened.
        execute("UPDATE dlq_entry SET payload = 'broken' WHERE id = ?", older);
        assertReplayError(older, 409);
        assertEquals(404, assertThrows(WebApplicationException.class,
                () -> resource.discard(id.toString())).getResponse().getStatus());
        assertEquals(2, sends.get());
        assertEquals(2, refreshes.size());
    }

    @Test
    void confirmedSendWithoutAStatusUpdateCannotReportSuccess() throws SQLException {
        try (Connection connection = repository.dataSource.getConnection();
             Statement sql = connection.createStatement()) {
            sql.execute("CREATE RULE suppress_update AS ON UPDATE TO dlq_entry DO INSTEAD NOTHING");
        }
        resource.replayProducer = new DlqReplayProducer() {
            @Override public void publish(String topic, String key, String payload) {
                sends.incrementAndGet();
            }
        };
        assertThrows(IllegalStateException.class, () -> resource.replay(id.toString()));
        assertEquals(1, sends.get());
        assertEquals("pending", repository.get(id).orElseThrow().status());
        assertTrue(refreshes.isEmpty());
    }

    private Pending pending() {
        return new Pending(repository.countPending(), repository.newestPendingAt());
    }

    private void assertReplayError(UUID entry, int status) {
        assertEquals(status, assertThrows(WebApplicationException.class,
                () -> resource.replay(entry.toString())).getResponse().getStatus());
    }

    private boolean waitingForLock() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             var query = connection.prepareStatement(
                     "SELECT 1 FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock'")) {
            query.setString(1, schema);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private String ciphertext(UUID entry) throws SQLException {
        try (Connection connection = repository.dataSource.getConnection();
             var query = connection.prepareStatement("SELECT payload FROM dlq_entry WHERE payload_encrypted AND id = ?")) {
            query.setObject(1, entry);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private void execute(String sql, UUID entry) throws SQLException {
        try (Connection connection = repository.dataSource.getConnection();
             var update = connection.prepareStatement(sql)) {
            update.setObject(1, entry);
            assertEquals(1, update.executeUpdate());
        }
    }
}
