package dev.codespire.orchestrator.dlq;

import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class DlqDelivery {
    static final String PAYLOAD = " { \"type\": \"ReviewGenerated\" }\n";

    static void deliver(DlqConsumer consumer, String topic, int partition, long offset, String key) {
        deliver(consumer, topic, partition, offset, key, PAYLOAD, "último");
    }

    static void deliver(DlqConsumer consumer, String topic, int partition, long offset, String key,
                        String payload, String reason) {
        var record = new ConsumerRecord<>(topic, partition, offset, key, payload);
        record.headers().add("dead-letter-reason", "first".getBytes(UTF_8));
        record.headers().add("dead-letter-reason", reason.getBytes(UTF_8));
        var metadata = Metadata.of(new IncomingKafkaRecordMetadata<>(record, "dlq-in"));
        // A Kafka tombstone has a null payload.
        var message = new Message<String>() {
            int acks;
            int nacks;

            @Override public String getPayload() { return payload; }
            @Override public Metadata getMetadata() { return metadata; }

            @Override public CompletionStage<Void> ack() {
                acks++;
                return CompletableFuture.completedFuture(null);
            }

            @Override public CompletionStage<Void> nack(Throwable cause) {
                nacks++;
                return CompletableFuture.completedFuture(null);
            }
        };
        consumer.on(message).toCompletableFuture().join();
        assertEquals(1, message.acks);
        assertEquals(0, message.nacks);
    }
}
