package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;

/**
 * Another worker raises the topic to 12 partitions while this one reads it and commands arrive. It takes up to 30 s until
 * this one sees them, so the records in a new partition are older than its first look at it.
 */
@QuarkusTest
@TestProfile(RaisedPartitionsTest.OfItsOwn.class)
class RaisedPartitionsTest extends BuildSlotsCase {

    /** With a topic that no other test raised. */
    public static class OfItsOwn extends TwoSlots {
    }

    private static final int PARTITIONS = 12;

    private final String topic = ConfigProvider.getConfig()
            .getValue("mp.messaging.incoming." + BUILD_LANE + ".topic", String.class);

    private final List<String> sent = new ArrayList<>();

    /** A producer that knows the old number asks for the new one by itself when it is told a partition above it. */
    @Test
    void everyCommandRunsOnceAlsoInAPartitionThatNobodyReadsYet() throws Exception {
        try (KafkaProducer<String, String> producer = producer()) {
            sendTo(0, producer);
            await(() -> arm.started.size() == 1);
            assertEquals(1, producer.partitionsFor(topic).size(), "guards the guard: the topic is raised after this");

            raise();
            for (int partition = PARTITIONS - 1; partition >= 0; partition--) {
                sendTo(partition, producer);
            }
        }

        await(() -> {
            arm.working.forEach(arm::end);
            return arm.started.size() >= sent.size() && arm.working.isEmpty();
        });
        assertEquals(new HashSet<>(sent), new HashSet<>(arm.started));
        assertEquals(sent.size(), arm.started.size(), "a command ran twice: " + arm.started);
    }

    private void raise() {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", brokers()))) {
            new BrokerTopics(admin, Duration.ofSeconds(30)).raise(topic, PARTITIONS);
        }
    }

    private void sendTo(int partition, KafkaProducer<String, String> producer) throws Exception {
        RunCommand command = commands.command();
        sent.add(command.runId());
        producer.send(new ProducerRecord<>(topic, partition, command.runId(), mapper.writeValueAsString(command)))
                .get(30, TimeUnit.SECONDS);
    }

    private static KafkaProducer<String, String> producer() {
        return new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
    }
}
