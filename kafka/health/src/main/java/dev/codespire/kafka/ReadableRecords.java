package dev.codespire.kafka;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;

/** Independent, manually assigned byte reads. Never join, deserialize application objects or commit. */
final class ReadableRecords {
    interface Result {
        void accept(TopicPartition partition, DeliveryTracker.Candidate token, boolean readable);
    }

    static Map<String, Object> settings(Map<String, ?> original) {
        Map<String, Object> config = new HashMap<>();
        for (String key : ConsumerConfig.configNames()) {
            if (original.get(key) != null) {
                config.put(key, original.get(key));
            }
        }
        config.remove("group.id");
        config.remove("group.instance.id");
        config.remove("interceptor.classes");
        config.remove("metric.reporters");
        config.put("client.id", original.get("client.id") + "-availability");
        config.put("enable.auto.commit", false);
        config.put("allow.auto.create.topics", false);
        config.put("auto.offset.reset", "none");
        config.put("key.deserializer", ByteArrayDeserializer.class);
        config.put("value.deserializer", ByteArrayDeserializer.class);
        config.put("max.poll.records", 32);
        config.put("fetch.min.bytes", 1);
        config.put("default.api.timeout.ms", 2000);
        config.put("request.timeout.ms", 2000);
        return config;
    }

    static void check(Map<String, Object> config, Map<TopicPartition, DeliveryTracker.Candidate> gaps, Result result) {
        var probe = new KafkaConsumer<byte[], byte[]>(config);
        try {
            read(probe, gaps, result);
        } finally {
            probe.close(Duration.ZERO);
        }
    }

    static void read(Consumer<byte[], byte[]> probe, Map<TopicPartition, DeliveryTracker.Candidate> gaps, Result result) {
        var remaining = new HashSet<>(gaps.keySet());
        probe.assign(remaining);
        gaps.forEach((partition, token) -> probe.seek(partition, token.position));
        // Kafka endOffsets honours isolation.level (last stable offset for read_committed).
        var ends = probe.endOffsets(remaining, Duration.ofSeconds(1));
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!remaining.isEmpty() && System.nanoTime() < deadline) {
            var records = probe.poll(Duration.ofMillis(250));
            for (var partition : new HashSet<>(remaining)) {
                boolean readable = !records.records(partition).isEmpty();
                // Empty polls are inconclusive until the probe has traversed the gap.
                if (readable || probe.position(partition, Duration.ZERO) >= ends.get(partition)) {
                    result.accept(partition, gaps.get(partition), readable);
                    remaining.remove(partition);
                }
            }
            probe.pause(records.partitions());
        }
    }
}
