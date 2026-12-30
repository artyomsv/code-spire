package dev.codespire.orchestrator.dlq;

import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class DlqDelivery implements Message<String> {
    static final String PAYLOAD = " { \"type\": \"ReviewGenerated\" }\n";

    private final String payload;
    private final Metadata metadata;
    final CompletableFuture<Void> acknowledged = CompletableFuture.completedFuture(null);
    int acks;
    int nacks;

    record Coordinates(String topic, int partition, long offset, long timestampMillis) {
        Coordinates(String topic, int partition, long offset) {
            this(topic, partition, offset, 1_700_000_000_000L);
        }
    }

    record Content(String key, String payload, String reason) {
        Content(String key) {
            this(key, PAYLOAD, "último");
        }
    }

    DlqDelivery(Coordinates coordinates, Content content) {
        payload = content.payload();
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                coordinates.topic(), coordinates.partition(), coordinates.offset(), coordinates.timestampMillis(),
                TimestampType.CREATE_TIME, -1, -1, content.key(), payload, new RecordHeaders(), Optional.empty());
        record.headers().add("dead-letter-reason", "first".getBytes(UTF_8));
        record.headers().add("dead-letter-reason", content.reason().getBytes(UTF_8));
        metadata = Metadata.of(new IncomingKafkaRecordMetadata<>(record, "dlq-in"));
    }

    @Override public String getPayload() { return payload; }
    @Override public Metadata getMetadata() { return metadata; }

    @Override public CompletionStage<Void> ack() {
        acks++;
        return acknowledged;
    }

    @Override public CompletionStage<Void> nack(Throwable cause) {
        nacks++;
        return CompletableFuture.completedFuture(null);
    }

    static void deliver(DlqConsumer consumer, Coordinates coordinates, Content content) {
        DlqDelivery message = new DlqDelivery(coordinates, content);
        assertSame(message.acknowledged, consumer.on(message));
        assertEquals(1, message.acks);
        assertEquals(0, message.nacks);
    }
}
