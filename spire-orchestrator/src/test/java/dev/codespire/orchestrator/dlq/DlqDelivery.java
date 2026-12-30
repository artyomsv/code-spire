package dev.codespire.orchestrator.dlq;

import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class DlqDelivery {
    static final String PAYLOAD = " { \"type\": \"ReviewGenerated\" }\n";

    static void deliver(DlqConsumer consumer, String topic, int partition, long offset, String key) {
        var record = new ConsumerRecord<>(topic, partition, offset, key, PAYLOAD);
        record.headers().add("dead-letter-reason", "first".getBytes(UTF_8));
        record.headers().add("dead-letter-reason", "último".getBytes(UTF_8));
        var metadata = Metadata.of(new IncomingKafkaRecordMetadata<>(record, "dlq-in"));
        var acks = new AtomicInteger();
        Message<String> message = Message.of(PAYLOAD, metadata, () -> {
            acks.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        });
        consumer.on(message).toCompletableFuture().join();
        assertEquals(1, acks.get());
    }
}
