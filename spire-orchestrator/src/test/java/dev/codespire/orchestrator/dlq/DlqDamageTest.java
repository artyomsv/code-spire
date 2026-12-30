package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class DlqDamageTest {
    @Inject DataSource dataSource;
    @Inject DlqRepository repository;
    @Inject ObjectMapper mapper;

    private final Map<UUID, String> listedPayloads = new HashMap<>();
    private final UUID older = UUID.randomUUID();
    private final UUID newer = UUID.randomUUID();
    private final Instant first = Instant.parse("2026-01-01T00:00:00Z");
    private final Instant last = first.plusSeconds(1);
    private final String marker = "TEST-private-" + UUID.randomUUID();
    private final String keyset = EncryptionService.generateKeysetBase64();
    private final AtomicInteger sends = new AtomicInteger();
    private final AtomicInteger decrypts = new AtomicInteger();
    private final AtomicInteger authenticationFailures = new AtomicInteger();
    private final AtomicInteger decodingFailures = new AtomicInteger();
    private final StringBuffer logs = new StringBuffer();
    private final Handler capture = new Handler() {
        private final SimpleFormatter formatter = new SimpleFormatter();
        @Override public void publish(LogRecord record) {
            if (record instanceof ExtLogRecord formatted) logs.append(formatted.getFormattedMessage());
            logs.append(formatter.format(record)); // Include throwable chains and suppressed exceptions.
        }
        @Override public void flush() {}
        @Override public void close() {}
    };

    @BeforeEach
    void seed() throws Exception {
        clearQueue();
        DlqPayloads payloads = new DlqPayloads();
        payloads.mapper = mapper;
        payloads.encryption = new EncryptionService(keyset) {
            @Override public String decryptString(String ciphertext, String aad) {
                decrypts.incrementAndGet();
                try {
                    return super.decryptString(ciphertext, aad);
                } catch (IllegalArgumentException invalidBase64) {
                    decodingFailures.incrementAndGet();
                    throw sensitiveFailure(invalidBase64);
                } catch (IllegalStateException unauthenticated) {
                    authenticationFailures.incrementAndGet();
                    throw sensitiveFailure(unauthenticated);
                }
            }

            // Make even a single forwarded cause observable at the HTTP and logging boundaries.
            private RuntimeException sensitiveFailure(RuntimeException cause) {
                return new IllegalStateException("TEST-sensitive-cause " + keyset, cause);
            }
        };
        QuarkusMock.installMockForType(payloads, DlqPayloads.class);
        QuarkusMock.installMockForType(new DlqReplayProducer() {
            @Override public void publish(String topic, String key, String payload) {
                sends.incrementAndGet();
            }
        }, DlqReplayProducer.class);
        record(older, first);
        record(newer, last);
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void clean() throws SQLException {
        Logger.getLogger("").removeHandler(capture);
        clearQueue();
    }

    private void clearQueue() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement delete = connection.prepareStatement("DELETE FROM dlq_entry")) {
            delete.executeUpdate();
        }
    }

    private void record(UUID id, Instant created) throws SQLException {
        String payload = """
                {"type":"FollowUpPosted","reviewId":"TEST-review","threadRef":{"value":"TEST-thread"},
                 "commentId":"%s","body":"%s"}
                """.formatted(id, marker);
        listedPayloads.put(id, payload);
        repository.record(new DlqRepository.Input(id, "TEST-key", "TEST-reason", payload));
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement("UPDATE dlq_entry SET created_at = ? WHERE id = ?")) {
            update.setTimestamp(1, Timestamp.from(created));
            update.setObject(2, id);
            assertEquals(1, update.executeUpdate());
        }
    }

    @Test
    void swappedCiphertextsFailForBothOwners() throws Exception {
        var original = snapshot();
        replace(newer, original.get(older).get("payload").asText());
        replace(older, original.get(newer).get("payload").asText());
        rejectThenDiscard(newer, authenticationFailures, new Expected(2, last, first));
        rejectThenDiscard(older, authenticationFailures, new Expected(1, first, null));
    }

    @Test
    void changedBytesStillDecodeButFailAuthentication() throws Exception {
        byte[] bytes = Base64.getDecoder().decode(snapshot().get(older).get("payload").asText());
        bytes[bytes.length - 1] ^= 1;
        replace(older, Base64.getEncoder().encodeToString(bytes));
        rejectThenDiscard(older, authenticationFailures, new Expected(2, last, last));
    }

    @Test
    void invalidBase64FailsDecoding() throws Exception {
        replace(newer, "!!!" + marker);
        rejectThenDiscard(newer, decodingFailures, new Expected(2, last, first));
    }

    @Test
    void encryptedFlagNeverAllowsPlaintextFallback() throws Exception {
        replace(newer, """
                {"type":"ReviewGenerated","finding":"%s"}
                """.formatted(marker));
        rejectThenDiscard(newer, decodingFailures, new Expected(2, last, first));
    }

    private void replace(UUID id, String value) throws SQLException {
        listedPayloads.put(id, "[Unreadable dead-letter payload]");
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE dlq_entry SET payload = ? WHERE id = ? AND payload_encrypted AND status = 'pending'")) {
            update.setString(1, value);
            update.setObject(2, id);
            assertEquals(1, update.executeUpdate());
        }
    }

    private record Expected(int count, Instant newest, Instant remaining) {}

    private void rejectThenDiscard(UUID id, AtomicInteger failures, Expected queue) throws Exception {
        var expected = snapshot();
        int prior = failures.get();
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> repository.get(id));
        assertEquals("Failed to decrypt dead-letter payload " + id, error.getMessage());
        assertNull(error.getCause());
        assertUnchanged(expected);
        assertEquals(prior + 1, failures.get());

        assertListing(id, expected);
        int afterListing = failures.get();
        assertTrue(afterListing > prior + 1);
        assertRejected(given().post("/api/dlq/{id}/replay", id), expected);
        assertEquals(afterListing + 1, failures.get());

        discard(id, queue);
        var actual = snapshot();
        expected.get(id).put("status", "discarded");
        expected.get(id).remove("updated_at");
        actual.get(id).remove("updated_at");
        assertTrue(expected.equals(actual), "Discard must preserve payload and routing metadata");
        assertEquals(0, sends.get());
        assertSafe(logs.toString(), expected);
    }

    private void discard(UUID id, Expected queue) {
        int attempts = decrypts.get();
        assertEquals(queue.count(), repository.countPending());
        assertEquals(queue.newest(), repository.newestPendingAt());
        given().delete("/api/dlq/{id}", id).then().statusCode(204);
        assertEquals(queue.count() - 1, repository.countPending());
        assertEquals(queue.remaining(), repository.newestPendingAt());
        assertEquals(attempts, decrypts.get());
    }

    private void assertListing(UUID damaged, Map<UUID, ObjectNode> expected) throws Exception {
        Response response = given().get("/api/dlq");
        assertEquals(200, response.statusCode());
        var entries = mapper.readTree(response.asString());
        assertEquals(repository.countPending(), entries.size());
        var pending = new HashMap<>(listedPayloads);
        pending.keySet().removeIf(id -> !"pending".equals(expected.get(id).get("status").asText()));
        assertTrue(pending.containsKey(damaged));
        for (var entry : entries) {
            UUID id = UUID.fromString(entry.get("id").asText());
            assertEquals(pending.remove(id), entry.get("payload").asText());
            ((ObjectNode) entry).remove("payload");
        }
        assertTrue(pending.isEmpty());
        assertSafe(entries.toString(), expected);
        assertSafe(response.headers().toString(), expected);
        assertUnchanged(expected);
    }

    private void assertRejected(Response response, Map<UUID, ObjectNode> expected) throws Exception {
        assertEquals(500, response.statusCode());
        assertSafe(response.asString(), expected);
        assertSafe(response.headers().toString(), expected);
        assertUnchanged(expected);
    }

    private void assertUnchanged(Map<UUID, ObjectNode> expected) throws Exception {
        assertEquals(0, sends.get());
        assertTrue(expected.equals(snapshot()), "Failed read must preserve the entire queue");
        assertSafe(logs.toString(), expected);
    }

    private void assertSafe(String output, Map<UUID, ObjectNode> rows) {
        assertFalse(output.contains(marker));
        assertFalse(output.contains("TEST-sensitive-cause"));
        assertFalse(output.contains(keyset));
        for (ObjectNode row : rows.values()) {
            assertFalse(output.contains(row.get("payload").asText()));
        }
    }

    private Map<UUID, ObjectNode> snapshot() throws Exception {
        Map<UUID, ObjectNode> rows = new HashMap<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement("SELECT id, row_to_json(d)::text FROM dlq_entry d");
             ResultSet result = query.executeQuery()) {
            while (result.next()) {
                rows.put(result.getObject(1, UUID.class), mapper.readValue(result.getString(2), ObjectNode.class));
            }
        }
        assertEquals(2, rows.size());
        return rows;
    }
}
