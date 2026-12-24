package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import io.smallrye.reactive.messaging.kafka.KafkaConsumer;
import io.smallrye.reactive.messaging.kafka.KafkaProducer;
import io.smallrye.reactive.messaging.kafka.KafkaShareConsumer;
import io.smallrye.reactive.messaging.kafka.impl.ReactiveKafkaConsumer;
import io.smallrye.reactive.messaging.kafka.impl.RuntimeKafkaSourceConfiguration;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;

/** What {@link RunChannels} does when a channel is not as it should be. {@link LeaveGroupTest} has the real broker. */
class RunChannelsTest {

    private static final String BUILDS = RunAckBudget.WORK_CHANNEL;

    private static final String REVIEWS = RunAckBudget.REVIEW_CHANNEL;

    private static final String SIGN_INS = RunAckBudget.SIGN_IN_CHANNEL;

    private final Map<String, Reader> readers = new HashMap<>();

    private final List<String> closed = new ArrayList<>();

    private final RunChannels channels = new RunChannels();

    /** The library's consumer without a client: only the two calls that a leave makes are answered. */
    private final class Reader extends ReactiveKafkaConsumer<String, String> {
        private final String channel;
        private final RuntimeException failure;
        final List<String> calls = new CopyOnWriteArrayList<>();
        /** How long the polling thread was held. */
        final CompletableFuture<Duration> hold = new CompletableFuture<>();

        Reader(String channel, RuntimeException failure) {
            super(Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, "example.invalid:9092",
                    ConsumerConfig.GROUP_ID_CONFIG, "TEST-group",
                    ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                    ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName()),
                    null, null, new RuntimeKafkaSourceConfiguration(channel, true, 2, 0, false, 0, 1, 1000), true, 1000,
                    true, false, created -> { }, (problem, isFatal) -> { }, null);
            this.channel = channel;
            this.failure = failure;
        }

        @Override
        public Uni<Void> runOnPollingThread(java.util.function.Consumer<Consumer<String, String>> action) {
            return Uni.createFrom().voidItem().invoke(() -> {
                calls.add("held");
                long begun = System.nanoTime();
                action.accept(null);
                hold.complete(Duration.ofNanos(System.nanoTime() - begun));
            }).runSubscriptionOn(Infrastructure.getDefaultExecutor());
        }

        @Override
        public void close() {
            calls.add("close");
            if (failure != null) {
                throw failure;
            }
            closed.add(channel);
        }
    }

    private record Clients(Map<String, Reader> readers) implements KafkaClientService {
        @Override
        @SuppressWarnings("unchecked")
        public <K, V> List<KafkaConsumer<K, V>> getConsumers(String channel) {
            KafkaConsumer<K, V> reader = (KafkaConsumer<K, V>) (KafkaConsumer<?, ?>) readers.get(channel);
            return reader == null ? List.of() : List.of(reader);
        }

        @Override
        public <K, V> List<KafkaShareConsumer<K, V>> getShareConsumers(String channel) {
            return List.of();
        }

        @Override
        public <K, V> KafkaProducer<K, V> getProducer(String channel) {
            throw new AssertionError("a leave sends nothing");
        }

        @Override
        public Set<String> getConsumerChannels() {
            return readers.keySet();
        }

        @Override
        public Set<String> getShareConsumerChannels() {
            return Set.of();
        }

        @Override
        public Set<String> getProducerChannels() {
            return Set.of();
        }
    }

    private String leaveAll() {
        channels.clients = new Clients(readers);
        return LoggedText.of(RunChannels.class, channels::leaveAll);
    }

    private void reader(String channel, RuntimeException failure) {
        readers.put(channel, new Reader(channel, failure));
    }

    @Test
    void everyChannelThatBringsNewWorkIsLeft() {
        reader(BUILDS, null);
        reader(REVIEWS, null);
        reader(SIGN_INS, null);

        leaveAll();

        assertEquals(List.of(BUILDS, REVIEWS, SIGN_INS), closed);
    }

    @Test
    void aChannelThatDoesNotExistIsPassedOver() {
        reader(REVIEWS, null);

        String logged = leaveAll();

        assertEquals(List.of(REVIEWS), closed);
        assertFalse(logged.contains("could not be left"), "a worker with its build lane off is no fault: " + logged);
    }

    @Test
    void aCloseThatFailsIsNamedAndDoesNotStopTheNext() {
        reader(BUILDS, new IllegalStateException("TEST close"));
        reader(REVIEWS, null);

        String logged = leaveAll();

        assertEquals(List.of(REVIEWS), closed);
        assertTrue(logged.contains("could not be left") && logged.contains(BUILDS), logged);
    }

    @Test
    void aCloseThatTakesLongerIsNoFault() {
        reader(BUILDS, new TimeoutException());
        reader(REVIEWS, null);

        String logged = leaveAll();

        assertEquals(List.of(REVIEWS), closed);
        assertFalse(logged.contains("could not be left"), logged);
    }

    /** A close between the library's look at its consumer and its next read fails the channel for good. */
    @Test
    void theReadsAreHeldBeforeTheClose() {
        reader(BUILDS, null);

        leaveAll();

        assertEquals(List.of("held", "close"), readers.get(BUILDS).calls);
    }

    /** A hold that ends at once protects nothing: the next read is queued before the close has begun. */
    @Test
    void theReadsStayHeldWhileTheCloseBegins() throws Exception {
        reader(BUILDS, null);

        leaveAll();

        Duration hold = readers.get(BUILDS).hold.get(10, TimeUnit.SECONDS);
        assertTrue(hold.toMillis() >= 10, "held for " + hold);
    }
}
