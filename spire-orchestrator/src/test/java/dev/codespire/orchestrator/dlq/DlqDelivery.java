package dev.codespire.orchestrator.dlq;

import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;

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

    DlqDelivery(String topic, int partition, long offset, String key, String payload, String reason) {
        this.payload = payload;
        var record = new ConsumerRecord<>(topic, partition, offset, key, payload);
        record.headers().add("dead-letter-reason", "first".getBytes(UTF_8));
        record.headers().add("dead-letter-reason", reason.getBytes(UTF_8));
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

    static void deliver(DlqConsumer consumer, String topic, int partition, long offset, String key) {
        deliver(consumer, topic, partition, offset, key, PAYLOAD, "último");
    }

    static void deliver(DlqConsumer consumer, String topic, int partition, long offset, String key,
                        String payload, String reason) {
        var message = new DlqDelivery(topic, partition, offset, key, payload, reason);
        assertSame(message.acknowledged, consumer.on(message));
        assertEquals(1, message.acks);
        assertEquals(0, message.nacks);
    }
}
