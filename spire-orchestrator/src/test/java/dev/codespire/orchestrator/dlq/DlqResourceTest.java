package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DlqResourceTest {
    @Inject DataSource dataSource;
    @Inject DlqRepository repository;
    @Inject ObjectMapper mapper;

    private record Send(String topic, String key, String payload) {}
    private record Stored(String ciphertext, String wholeRow) {}

    private final List<Send> sends = new CopyOnWriteArrayList<>();
    private final String marker = "TEST-private-" + UUID.randomUUID();
    private DlqEntry oldest;
    private DlqEntry discarded;
    private DlqEntry replayed;
    private DlqEntry newest;
    private List<Stored> before;

    @BeforeEach
    void seed() throws SQLException {
        // The endpoint lists the entire test queue, including rows left by attention fixtures.
        clearQueue();
        QuarkusMock.installMockForType(new DlqReplayProducer() {
            @Override public void publish(String topic, String key, String payload) {
                sends.add(new Send(topic, key, payload));
            }
        }, DlqReplayProducer.class);

        replayed = record(3, "replayed");
        newest = record(4, "pending");
        oldest = record(1, "pending");
        discarded = record(2, "discarded");
        before = snapshot();
        assertEquals(4, before.size());
    }

    @AfterEach
    void clearQueue() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement delete = connection.prepareStatement("DELETE FROM dlq_entry")) {
            delete.executeUpdate();
        }
    }

    private DlqEntry record(int index, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        String key = "TEST-key-" + index;
        String reason = "TEST-reason-" + index;
        String payload = """
                {"type":"ReviewGenerated", "finding":"%s-%d 雪"}
                """.formatted(marker, index);
        Instant created = Instant.parse("2026-01-01T00:00:00Z").plusSeconds(index);
        repository.record(new DlqRepository.Input(id, key, reason, payload));
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE dlq_entry SET created_at = ?, status = ? WHERE id = ?")) {
            update.setTimestamp(1, Timestamp.from(created));
            update.setString(2, status);
            update.setObject(3, id);
            assertEquals(1, update.executeUpdate());
        }
        return new DlqEntry(id.toString(), key, "ReviewGenerated", "cs.results", reason, payload, status, created);
    }

    private List<Stored> snapshot() throws SQLException {
        List<Stored> rows = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement("""
                     SELECT payload_encrypted, payload, row_to_json(d)::text FROM dlq_entry d ORDER BY id
                     """);
             ResultSet result = query.executeQuery()) {
            while (result.next()) {
                assertTrue(result.getBoolean(1));
                assertFalse(result.getString(2).isBlank());
                assertFalse(result.getString(3).contains(marker));
                rows.add(new Stored(result.getString(2), result.getString(3)));
            }
        }
        return rows;
    }

    @Test
    @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void adminInspectsDecryptedEntriesNewestFirstThenReplaysAndDiscards() throws Exception {
        assertList("/api/dlq", newest, oldest);
        assertList("/api/dlq?pending=false", newest, replayed, discarded, oldest);
        assertEquals(before, snapshot());
        assertTrue(sends.isEmpty());

        assertEquals(json(newest, "replayed"), read(given().post("/api/dlq/{id}/replay", newest.id())));
        given().delete("/api/dlq/{id}", oldest.id()).then().statusCode(204);
        assertEquals(List.of(new Send("cs.results", newest.kafkaKey(), newest.payload())), sends);
        assertEquals("replayed", repository.get(UUID.fromString(newest.id())).orElseThrow().status());
        assertEquals("discarded", repository.get(UUID.fromString(oldest.id())).orElseThrow().status());
    }

    private void assertList(String path, DlqEntry... entries) throws IOException {
        var expected = mapper.createArrayNode();
        for (DlqEntry entry : entries) {
            expected.add(json(entry, entry.status()));
        }
        assertEquals(expected, read(given().get(path)));
    }

    private JsonNode read(Response response) throws IOException {
        response.then().statusCode(200);
        return mapper.readTree(response.asByteArray());
    }

    // Keep the public field set independent of future record components and storage columns.
    private JsonNode json(DlqEntry entry, String status) {
        return mapper.valueToTree(Map.of(
                "id", entry.id(), "kafkaKey", entry.kafkaKey(), "messageType", entry.messageType(),
                "originalTopic", entry.originalTopic(), "reason", entry.reason(), "payload", entry.payload(),
                "status", status, "createdAt", entry.createdAt().toString()));
    }

    @Test
    void anonymousCannotInspectReplayOrDiscard() throws SQLException {
        assertDenied(401);
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void viewerCannotInspectReplayOrDiscard() throws SQLException {
        assertDenied(403);
    }

    private void assertDenied(int status) throws SQLException {
        assertDenied(status, given().get("/api/dlq"));
        assertDenied(status, given().get("/api/dlq?pending=false"));
        assertDenied(status, given().post("/api/dlq/{id}/replay", newest.id()));
        assertDenied(status, given().delete("/api/dlq/{id}", oldest.id()));
    }

    private void assertDenied(int status, Response response) throws SQLException {
        assertEquals(status, response.statusCode());
        String body = response.asString();
        assertFalse(body.contains(marker));
        for (Stored row : before) {
            assertFalse(body.contains(row.ciphertext()));
        }
        assertTrue(sends.isEmpty());
        assertEquals(before, snapshot());
    }
}
