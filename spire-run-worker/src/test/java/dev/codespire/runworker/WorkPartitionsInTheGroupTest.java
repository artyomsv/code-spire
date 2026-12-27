package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;

/** The application's own listener, while a second worker joins the group and leaves it. */
@QuarkusTest
@TestProfile(WorkPartitionsInTheGroupTest.OfItsOwn.class)
class WorkPartitionsInTheGroupTest extends BuildSlotsCase {

    /** With a topic that no other test raised. */
    public static class OfItsOwn extends OneSlot {
    }

    private static final List<Integer> ALL = List.of(0, 1, 2);

    @Inject
    WorkPartitions partitions;

    private static String setting(String name) {
        return ConfigProvider.getConfig().getValue("mp.messaging.incoming." + BUILD_LANE + "." + name, String.class);
    }

    @Test
    void theListFollowsTheBroker() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", brokers()))) {
            new TopicPartitions(new BrokerTopics(admin, Duration.ofSeconds(30)), ALL.size()).ensure(setting("topic"));
        }
        await(() -> partitions.now().equals(ALL));

        try (KafkaConsumer<String, String> other = anotherWorker()) {
            await(() -> {
                other.poll(Duration.ofMillis(200));
                return !other.assignment().isEmpty() && partitions.now().size() + other.assignment().size() == ALL.size();
            });
            TreeSet<Integer> both = new TreeSet<>(partitions.now());
            other.assignment().forEach(partition -> both.add(partition.partition()));
            assertEquals(ALL, List.copyOf(both), "one partition, two readers");
        }

        await(() -> partitions.now().equals(ALL));
    }

    private static KafkaConsumer<String, String> anotherWorker() {
        KafkaConsumer<String, String> other = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers(),
                ConsumerConfig.GROUP_ID_CONFIG, setting("group.id"),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class));
        other.subscribe(List.of(setting("topic")));
        return other;
    }
}
