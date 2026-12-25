package dev.codespire.runworker;

import io.quarkus.test.junit.QuarkusTestProfile;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.reactive.messaging.health.HealthReport;
import io.smallrye.reactive.messaging.kafka.KafkaConnector;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.spi.Connector;

/**
 * Channels of a test's own, made from the library's connector with the settings of the run lanes. A closed channel does not
 * come back, and one test ends with a failed channel, so the application is of its own too ({@link OfItsOwn}).
 */
abstract class LeaveGroupCase {

    public static class OfItsOwn implements QuarkusTestProfile {
    }

    /** A member that left without a word is replaced after 45 s, the client's session timeout. */
    static final Duration WITHIN_SECONDS = Duration.ofSeconds(25);

    static final Duration LONG = Duration.ofMinutes(30);

    @Inject
    @Connector(KafkaConnector.CONNECTOR_NAME)
    KafkaConnector connector;

    @Inject
    RunChannels channels;

    /** One channel, its topic and its group, all of one name. It keeps what it took; nothing is acked by itself. */
    final class Lane implements Flow.Subscriber<Message<?>> {
        final String name = "TEST-lane-" + UUID.randomUUID();
        final List<Message<?>> taken = new CopyOnWriteArrayList<>();
        final int partitions;
        private final int slots;
        private volatile Flow.Subscription subscription;

        Lane(int slots, Duration maxAge) throws Exception {
            this(slots, maxAge, 1);
        }

        Lane(int slots, Duration maxAge, int partitions) throws Exception {
            this.slots = slots;
            this.partitions = partitions;
            createTopic(name, partitions);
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

        /** The channel's liveness says it, which is what the tests read. */
        @Override public void onError(Throwable failure) { }

        @Override public void onComplete() { }

        /** A handler returned, so its thread asks for the next record. */
        void freeOneSlot() {
            subscription.request(1);
        }

        List<Object> payloads() {
            return taken.stream().map(message -> (Object) message.getPayload()).toList();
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

    static Config settings(String name, Duration maxAge) {
        Map<String, String> settings = new HashMap<>();
        List.of("channel-name", "topic", "group.id").forEach(property -> settings.put(property, name));
        settings.put("bootstrap.servers", BuildSlotsCase.brokers());
        settings.put("value.deserializer", StringDeserializer.class.getName());
        settings.put("auto.offset.reset", "earliest");
        settings.put("max.poll.records", "1");
        settings.put("max-queue-size-factor", "1");
        settings.put("throttled.unprocessed-record-max-age.ms", String.valueOf(maxAge.toMillis()));
        settings.put("auto.commit.interval.ms", "1000"); // How often the library commits, and looks at the ages.
        settings.put("tracing-enabled", "false");
        return new SmallRyeConfigBuilder().withSources(new PropertiesConfigSource(settings, "TEST-lane", 100)).build();
    }

    static void createTopic(String name, int partitions) throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", BuildSlotsCase.brokers()))) {
            admin.createTopics(List.of(new NewTopic(name, partitions, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }
    }

    /** To each partition in turn. */
    static void send(Lane lane, String... values) {
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BuildSlotsCase.brokers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            for (int i = 0; i < values.length; i++) {
                producer.send(new ProducerRecord<>(lane.name, i % lane.partitions, "TEST-key", values[i]));
            }
            producer.flush();
        }
    }

    /**
     * The next worker, as a plain client. The broker's assignor gives the one partition to the first member by name, so
     * this one, being last, gets nothing while the lane is in the group.
     */
    static KafkaConsumer<String, String> nextWorkerOf(Lane lane) {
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
    static List<String> read(KafkaConsumer<String, String> worker, int records) {
        List<String> read = new ArrayList<>();
        long deadline = System.nanoTime() + WITHIN_SECONDS.toNanos();
        while (read.size() < records && System.nanoTime() < deadline) {
            worker.poll(Duration.ofMillis(200)).forEach(record -> read.add(record.value()));
        }
        return read;
    }
}
