package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * A whole worker that drains while it works (artyomsv/code-spire#678). The script's part, the file, is played by the test.
 *
 * <p>One test for each class: a channel that was closed does not come back. The scheduler is off in a test, so each look
 * is a call here.
 */
abstract class DrainCase extends WorkerStopCase {

    /** Far less than the 45 s after which the broker gives up a member that left without a word. */
    private static final Duration WITHIN_SECONDS = Duration.ofSeconds(25);

    @Inject
    WorkerDrain injected;

    @Inject
    WorkInHand hand;

    /** The bean itself: a field that is set on its proxy changes nothing. */
    WorkerDrain drain;

    @BeforeEach
    void aDirectoryOfItsOwn() throws IOException {
        drain = ClientProxy.unwrap(injected);
        drain.directory = Files.createTempDirectory("TEST-drain");
    }

    @AfterEach
    void removeTheDirectory() throws IOException {
        for (String file : List.of(WorkerDrain.ASKED, WorkerDrain.SEEN, WorkerDrain.ENDED)) {
            Files.deleteIfExists(file(file));
        }
        Files.deleteIfExists(drain.directory);
    }

    private Path file(String name) {
        return drain.directory.resolve(name);
    }

    void asksForADrain() throws IOException {
        Files.createFile(file(WorkerDrain.ASKED));
        drain.look();
        assertTrue(hand.isDraining(), "the drain did not begin; is this worker live?");
    }

    void assertStillDraining() {
        drain.look();
        assertFalse(Files.exists(file(WorkerDrain.ENDED)), "the stop that follows would cut " + hand.names());
    }

    void waitUntilDrained() throws Exception {
        await(() -> {
            drain.look();
            return Files.exists(file(WorkerDrain.ENDED));
        });
        assertEquals("", Files.readString(file(WorkerDrain.ENDED)));
    }

    /** The runs whose commands the lane's group gives to another member now, until there are so many. */
    static List<String> theNextWorkerReads(String lane, int commands) {
        String channel = "mp.messaging.incoming." + lane;
        List<String> read = new ArrayList<>();
        try (KafkaConsumer<String, String> next = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers(),
                ConsumerConfig.GROUP_ID_CONFIG, valueOf(channel + ".group.id"),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            next.subscribe(List.of(valueOf(channel + ".topic")));
            long deadline = System.nanoTime() + WITHIN_SECONDS.toNanos();
            while (read.size() < commands && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : next.poll(Duration.ofMillis(200))) {
                    read.add(record.key());
                }
            }
        }
        return read;
    }

    /** How many workers the broker counts in the lane's group. */
    static int membersOf(String lane) {
        String group = valueOf("mp.messaging.incoming." + lane + ".group.id");
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", brokers()))) {
            return admin.describeConsumerGroups(List.of(group)).describedGroups().get(group).get(30, TimeUnit.SECONDS)
                    .members().size();
        } catch (Exception unread) {
            throw new IllegalStateException("the members of " + group + " could not be read", unread);
        }
    }

    private static String valueOf(String property) {
        return ConfigProvider.getConfig().getValue(property, String.class);
    }
}
