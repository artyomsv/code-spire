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
import java.util.concurrent.CopyOnWriteArrayList;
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

    /**
     * The library's consumer without a client: only the two calls that a leave makes are answered. A close that comes while
     * the polling thread is held says so.
     */
    private class Reader extends ReactiveKafkaConsumer<String, String> {
        private final String channel;
        private final RuntimeException failure;
        final List<String> calls = new CopyOnWriteArrayList<>();
        private volatile boolean isHeld;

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
                isHeld = true;
                action.accept(null);
                isHeld = false;
            }).runSubscriptionOn(Infrastructure.getDefaultExecutor());
        }

        @Override
        public void close() {
            calls.add(isHeld ? "close while held" : "close");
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

    @Test
    void aRetryQueuedBeforeTheCloseCannotSeekDuringIt() {
        List<String> sought = new ArrayList<>();
        readers.put(BUILDS, new Reader(BUILDS, null) {
            @Override
            public void close() {
                assertFalse(channels.refreshIfActive(BUILDS, () -> sought.add(BUILDS)));
                super.close();
            }
        });
        leaveAll();
        assertTrue(channels.refreshIfActive(RunAckBudget.CONTROL_CHANNEL, () -> sought.add("control")));
        assertEquals(List.of("control"), sought);
    }

    private String leaveAll() {
        channels.hold = Duration.ofSeconds(5); // The close waits for no hold here.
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
        assertFalse(logged.contains("did not close"), "a worker with its build lane off is no fault: " + logged);
    }

    @Test
    void aCloseThatFailsIsNamedAndDoesNotStopTheNext() {
        reader(BUILDS, new IllegalStateException("TEST close"));
        reader(REVIEWS, null);

        String logged = leaveAll();

        assertEquals(List.of(REVIEWS), closed);
        assertTrue(logged.contains("did not close cleanly") && logged.contains(BUILDS), logged);
    }

    @Test
    void aCloseThatTakesLongerIsNoFault() {
        reader(BUILDS, new TimeoutException());
        reader(REVIEWS, null);

        String logged = leaveAll();

        assertEquals(List.of(REVIEWS), closed);
        assertFalse(logged.contains("did not close"), logged);
    }

    /** A close between the library's look at its consumer and its next read fails the channel for good. */
    @Test
    void theReadsAreHeldBeforeTheClose() {
        reader(BUILDS, null);

        leaveAll();

        assertEquals(List.of("held", "close while held"), readers.get(BUILDS).calls);
    }

    /** The other tests here hold for longer. The library marks its consumer closed within this time. */
    @Test
    void aWorkerHoldsLongEnoughForTheCloseToBegin() {
        assertTrue(new RunChannels().hold.toMillis() >= 10, "a close may come between the look and the read");
    }

    /** Else what the close breaks would bring this worker's liveness down. */
    @Test
    void aChannelCountsAsLeftBeforeItsClose() {
        List<Boolean> asked = new ArrayList<>();
        readers.put(BUILDS, new Reader(BUILDS, null) {
            @Override
            public void close() {
                asked.add(channels.hasLeft(BUILDS));
            }
        });

        leaveAll();

        assertEquals(List.of(true), asked);
        assertFalse(channels.hasLeft(REVIEWS), "there is none here");
    }

    /** The library reads no more from it, so whatever the broken close reports later must not restart a worker that drains. */
    @Test
    void aChannelWhoseCloseFailedCountsAsLeftToo() {
        reader(BUILDS, new IllegalStateException("TEST close"));
        reader(REVIEWS, new TimeoutException());

        leaveAll();

        assertTrue(channels.hasLeft(BUILDS));
        assertTrue(channels.hasLeft(REVIEWS), "it closes, only later");
    }
}
