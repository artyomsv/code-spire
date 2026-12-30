package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import jakarta.inject.Inject;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.restassured.RestAssured.given;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DlqIngestionTest {
    private static final String REVIEW_ID = "review::TEST-work/app#7";
    private static final String COMMIT = "a".repeat(40);
    private final String key = "TEST-dlq-" + UUID.randomUUID();

    @Inject DlqConsumer consumer;
    @Inject ObjectMapper mapper;
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;

    @AfterEach
    void clean() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement delete = connection.prepareStatement("DELETE FROM dlq_entry WHERE kafka_key = ?")) {
            delete.setString(1, key);
            delete.executeUpdate();
        }
    }

    @Test
    @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void replayPublishesTheOriginalReviewBytesAndRetainsTheCiphertext() throws Exception {
        String marker = "TEST-private-finding-" + UUID.randomUUID();
        Finding finding = new Finding("src/A.java", new LineRange(3, 3), Severity.MAJOR, marker + " 雪 café", null);
        ReviewResult result = new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 1, 1));
        String value = " \n\t" + mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                new IntegrationEvent.ReviewGenerated(REVIEW_ID, 7, COMMIT, result)) + "  \r\n";
        assertTrue(value.contains("雪 café"));
        Stored pending = ingest(value, marker);
        assertEquals(pending, ingest(value, marker), "Redelivery must retain the original ciphertext");

        record Send(String topic, String key, byte[] bytes) {}
        List<Send> sends = new CopyOnWriteArrayList<>();
        QuarkusMock.installMockForType(new DlqReplayProducer() {
            @Override public void publish(String topic, String kafkaKey, String payload) {
                sends.add(new Send(topic, kafkaKey, new StringSerializer().serialize(topic, payload)));
            }
        }, DlqReplayProducer.class);

        given().when().post("/api/dlq/{id}/replay", pending.id()).then().statusCode(200);

        assertEquals(1, sends.size());
        Send send = sends.getFirst();
        assertEquals("cs.results", send.topic());
        assertEquals(key, send.key());
        assertArrayEquals(value.getBytes(UTF_8), send.bytes());
        assertEquals(pending, assertEncrypted(value, marker, "replayed"));
    }

    @Test
    void harnessReviewContextIsEncrypted() throws Exception {
        String marker = "TEST-private-context-" + UUID.randomUUID();
        HarnessReviewInputs inputs = new HarnessReviewInputs(List.of(
                new HarnessReviewInputs.InputFile(HarnessReviewInputs.CONTEXT, marker)));
        ingest(mapper.writeValueAsString(new IntegrationEvent.HarnessReviewPrepared(
                REVIEW_ID, 7, COMMIT, 1, ReviewRunBinding.Kind.REVIEW, inputs)), marker);
    }

    @Test
    void harnessReplyThreadIsEncrypted() throws Exception {
        String marker = "TEST-private-thread-" + UUID.randomUUID();
        HarnessReviewInputs inputs = new HarnessReviewInputs(List.of(
                new HarnessReviewInputs.InputFile(HarnessReviewInputs.THREAD, marker)));
        ingest(mapper.writeValueAsString(new IntegrationEvent.HarnessReplyPrepared(
                REVIEW_ID, 7, COMMIT, new ThreadRef("TEST-thread"), "TEST-comment", 1, inputs)), marker);
    }

    private Stored ingest(String value, String marker) throws SQLException {
        assertTrue(value.contains(marker));
        ConsumerRecord<String, String> record = new ConsumerRecord<>("cs.dlq", 0, 0, key, value);
        Metadata metadata = Metadata.of(new IncomingKafkaRecordMetadata<>(record, "dlq-in"));
        consumer.on(Message.of(value, metadata)).toCompletableFuture().join();
        return assertEncrypted(value, marker, "pending");
    }

    private record Stored(UUID id, String ciphertext) {}

    private Stored assertEncrypted(String value, String marker, String status) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement("""
                     SELECT id, status, payload_encrypted, payload, row_to_json(d)::text AS whole_row
                     FROM dlq_entry d WHERE kafka_key = ?
                     """)) {
            query.setString(1, key);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(status, rows.getString("status"));
                assertTrue(rows.getBoolean("payload_encrypted"));
                assertFalse(rows.getString("whole_row").contains(marker));
                UUID id = rows.getObject("id", UUID.class);
                String ciphertext = rows.getString("payload");
                assertFalse(ciphertext.isBlank());
                assertEquals(value, encryption.decryptString(ciphertext, "dlq-entry:" + id + ":payload"));
                assertFalse(rows.next());
                return new Stored(id, ciphertext);
            }
        }
    }
}
