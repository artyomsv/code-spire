package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.reactive.messaging.health.HealthReport;
import io.smallrye.reactive.messaging.kafka.KafkaConnector;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.spi.Connector;
import org.junit.jupiter.api.Test;

/**
 * What the messaging library and a real broker do when {@link RunChannels} leaves a group (artyomsv/code-spire#678).
 * The library has no public call for it, so each statement that a drain relies on has a test here.
 *
 * <p>Each test makes channels of its own from the library's connector, with one partition and the settings of the run
 * lanes. A closed channel does not come back, and one test ends with a failed channel, so the application is of its own.
 */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(LeaveGroupTest.OfItsOwn.class)
class LeaveGroupTest {

    public static class OfItsOwn implements QuarkusTestProfile {
    }

    /** A member that left without a word is replaced after 45 s, the client's session timeout. */
    private static final Duration WITHIN_SECONDS = Duration.ofSeconds(25);

    private static final Duration MAX_AGE = Duration.ofSeconds(3);

    private static final Duration LONG = Duration.ofMinutes(30);

    private static final int ROUNDS = 20;

    @Inject
    @Connector(KafkaConnector.CONNECTOR_NAME)
    KafkaConnector connector;

    @Inject
    RunChannels channels;

    /** One channel, its topic and its group, all of one name. It keeps what it took; nothing is acked by itself. */
    private final class Lane implements Flow.Subscriber<Message<?>> {
        final String name = "TEST-lane-" + UUID.randomUUID();
        final List<Message<?>> taken = new CopyOnWriteArrayList<>();
        private final int slots;
        private volatile Flow.Subscription subscription;

        Lane(int slots, Duration maxAge) throws Exception {
            this.slots = slots;
            createTopic(name);
            connector.getPublisher(settings(name, maxAge)).subscribe(this);
        }

        @Override
        public void onSubscribe(Flow.Subscription given) {
            subscription = given;
            given.request(slots);
        }

        @Override
        public void onNext(Message<?> message) {
            taken.add(message);
        }

        @Override
        public void onError(Throwable failure) {
            // The channel's liveness says it, which is what the tests read.
        }

        @Override
        public void onComplete() {
        }

        /** A handler returned, so its thread asks for the next record. */
        void freeOneSlot() {
            subscription.request(1);
        }

        List<Object> payloads() {
            List<Object> payloads = new ArrayList<>();
            taken.forEach(message -> payloads.add(message.getPayload()));
            return payloads;
        }

        void ack(int index) throws Exception {
            taken.get(index).ack().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }

        boolean isAlive() {
            return verdict(connector.getLiveness());
        }

        boolean isReady() {
            return verdict(connector.getReadiness());
        }

        private boolean verdict(HealthReport report) {
            return report.getChannels().stream().filter(channel -> channel.getChannel().equals(name)).findFirst()
                    .orElseThrow().isOk();
        }
    }

    private static Config settings(String name, Duration maxAge) {
        Map<String, String> settings = new HashMap<>();
        settings.put("channel-name", name);
        settings.put("topic", name);
        settings.put("group.id", name);
        settings.put("bootstrap.servers", BuildSlotsCase.brokers());
        settings.put("value.deserializer", StringDeserializer.class.getName());
        settings.put("auto.offset.reset", "earliest");
        settings.put("max.poll.records", "1");
        settings.put("max-queue-size-factor", "1");
        settings.put("throttled.unprocessed-record-max-age.ms", String.valueOf(maxAge.toMillis()));
        // How often the library commits, and looks at the ages. Its own 5 s would miss a short age.
        settings.put("auto.commit.interval.ms", String.valueOf(Math.min(5000, maxAge.toMillis() / 3)));
        settings.put("tracing-enabled", "false");
        return new SmallRyeConfigBuilder().withSources(new PropertiesConfigSource(settings, "TEST-lane", 100)).build();
    }

    private static void createTopic(String name) throws Exception {
        try (AdminClient admin = AdminClient.create(
                Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BuildSlotsCase.brokers()))) {
            admin.createTopics(List.of(new NewTopic(name, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }
    }

    private static void send(Lane lane, String... values) {
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BuildSlotsCase.brokers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            for (String value : values) {
                producer.send(new ProducerRecord<>(lane.name, "TEST-key", value));
            }
            producer.flush();
        }
    }

    /**
     * The next worker, as a plain client. The broker's assignor gives the one partition to the first member by name, so
     * this one, being last, gets nothing while the lane is in the group.
     */
    private static KafkaConsumer<String, String> nextWorkerOf(Lane lane) {
        KafkaConsumer<String, String> next = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BuildSlotsCase.brokers(),
                ConsumerConfig.GROUP_ID_CONFIG, lane.name,
                ConsumerConfig.CLIENT_ID_CONFIG, "zz-TEST-next-worker",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class));
        next.subscribe(List.of(lane.name));
        return next;
    }

    /** What it reads until it has so many records, or the time is over. */
    private static List<String> read(KafkaConsumer<String, String> worker, int records) {
        List<String> read = new ArrayList<>();
        long deadline = System.nanoTime() + WITHIN_SECONDS.toNanos();
        while (read.size() < records && System.nanoTime() < deadline) {
            for (ConsumerRecord<String, String> record : worker.poll(Duration.ofMillis(200))) {
                read.add(record.value());
            }
        }
        return read;
    }

    @Test
    void anotherMemberGetsTheNextRecordAfterThisOneLeft() throws Exception {
        Lane lane = new Lane(1, LONG);
        send(lane, "first");
        BuildSlotsCase.await(() -> lane.taken.size() == 1);
        lane.ack(0);
        try (KafkaConsumer<String, String> next = nextWorkerOf(lane)) {
            BuildSlotsCase.await(() -> {
                next.poll(Duration.ofMillis(200));
                return next.groupMetadata().generationId() > 0;
            });
            assertEquals(Set.of(), next.assignment(), "guards the guard: both are members, and the lane has the partition");

            channels.leave(lane.name);
            send(lane, "second");

            assertTrue(read(next, 1).contains("second"), "nobody read a record that came after the lane had left");
        }
        assertTrue(lane.isAlive());
    }

    @Test
    void anUnackedRecordGoesToTheNextMemberAndAnAckedOneDoesNot() throws Exception {
        Lane lane = new Lane(2, LONG);
        send(lane, "acked", "unacked", "waiting for a slot");
        BuildSlotsCase.await(() -> lane.taken.size() == 2);
        lane.ack(0);

        channels.leave(lane.name);
        lane.freeOneSlot();

        try (KafkaConsumer<String, String> next = nextWorkerOf(lane)) {
            assertEquals(List.of("unacked", "waiting for a slot"), read(next, 2));
        }
        assertEquals(List.of("acked", "unacked"), lane.payloads(), "a slot that is free later gets nothing more");
        assertTrue(lane.isAlive(), "and asking for more does not fail the channel");
    }

    @Test
    void anAckAfterTheCloseCompletes() throws Exception {
        Lane lane = new Lane(1, LONG);
        send(lane, "in hand");
        BuildSlotsCase.await(() -> lane.taken.size() == 1);

        channels.leave(lane.name);

        lane.ack(0);
        assertTrue(lane.isAlive());
    }

    @Test
    void anUnackedRecordFailsNoChannelAfterTheClose() throws Exception {
        Lane left = new Lane(1, MAX_AGE);
        Lane stays = new Lane(1, MAX_AGE);
        send(left, "in hand");
        send(stays, "in hand");
        BuildSlotsCase.await(() -> left.taken.size() == 1 && stays.taken.size() == 1);

        channels.leave(left.name);

        BuildSlotsCase.await(() -> !stays.isAlive()); // Guards the guard: the age does fail a channel that stays.
        Thread.sleep(MAX_AGE); // More of the library's looks at the ages. A slow host makes this only longer.
        assertTrue(left.isAlive(), "a record that this worker gave back failed its channel");
    }

    @Test
    void theOtherChannelStillDelivers() throws Exception {
        Lane left = new Lane(1, LONG);
        Lane other = new Lane(2, LONG);
        send(left, "in hand");
        send(other, "in hand");
        BuildSlotsCase.await(() -> left.taken.size() == 1 && other.taken.size() == 1);

        channels.leave(left.name);
        send(other, "after it");

        BuildSlotsCase.await(() -> other.taken.size() == 2);
        assertTrue(other.isAlive());
    }

    @Test
    void leavingWhileRecordsArriveKeepsLivenessUp() throws Exception {
        String[] many = new String[500];
        Arrays.fill(many, "one of many");
        List<Lane> lanes = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            Lane lane = new Lane(many.length, LONG);
            lanes.add(lane);
            send(lane, many);
            BuildSlotsCase.await(() -> !lane.taken.isEmpty());

            channels.leave(lane.name);
        }

        assertEquals(List.of(), lanes.stream().filter(lane -> !lane.isAlive()).map(lane -> lane.name).toList());
        assertTrue(lanes.stream().anyMatch(lane -> lane.taken.size() < many.length),
                "guards the guard: at least one lane was left while it read");
    }

    /** The image's health check asks for readiness, so a worker that drains reads unhealthy. The guide says so. */
    @Test
    void readinessAfterTheCloseIsWhatTheGuideSays() throws Exception {
        Lane lane = new Lane(1, LONG);
        send(lane, "in hand");
        BuildSlotsCase.await(() -> lane.taken.size() == 1 && lane.isReady());

        channels.leave(lane.name);

        assertFalse(lane.isReady());
        assertTrue(lane.isAlive());
    }
}
