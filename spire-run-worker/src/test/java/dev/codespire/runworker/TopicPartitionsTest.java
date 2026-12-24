package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import org.apache.kafka.common.errors.InvalidPartitionsException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.junit.jupiter.api.Test;

/** One topic on a fake broker: what is asked, and what a person is told. */
class TopicPartitionsTest {

    private static final String TOPIC = "TEST-topic";

    private final Broker broker = new Broker();

    private final class Broker implements TopicPartitions.Topics {
        final List<String> asked = new ArrayList<>();
        int present;
        /** What another worker makes of the number, just before this one's change. */
        IntUnaryOperator another = now -> now;
        RuntimeException refusesTheLook;
        RuntimeException refusesTheChange;

        @Override
        public int partitionsOf(String topic) {
            asked.add("look");
            if (refusesTheLook != null) {
                throw refusesTheLook;
            }
            return present;
        }

        @Override
        public void create(String topic, int partitions) {
            change("create", partitions);
        }

        @Override
        public void raise(String topic, int partitions) {
            change("raise", partitions);
        }

        private void change(String how, int partitions) {
            asked.add(how + " " + partitions);
            if (refusesTheChange != null) {
                throw refusesTheChange;
            }
            present = another.applyAsInt(present);
            if (how.equals("create") && present > 0) {
                throw new TopicExistsException("TEST exists");
            }
            if (present >= partitions) {
                throw new InvalidPartitionsException("TEST has as many");
            }
            present = partitions;
        }
    }

    private String ensure() {
        return LoggedText.of(TopicPartitions.class, () -> new TopicPartitions(broker, 12).ensure(TOPIC));
    }

    @Test
    void aMissingTopicIsCreatedAndASmallOneIsRaised() {
        ensure();
        assertEquals(List.of("look", "create 12"), broker.asked);

        broker.asked.clear();
        broker.present = 5;
        ensure();
        assertEquals(List.of("look", "raise 12"), broker.asked);
    }

    @Test
    void enoughPartitionsAreLeftAsTheyAre() {
        for (int present : List.of(12, 13)) {
            broker.asked.clear();
            broker.present = present;
            assertEquals("", ensure());
            assertEquals(List.of("look"), broker.asked);
        }
    }

    /** An older worker, a consumer or a producer created it with one partition in between. */
    @Test
    void aTopicThatAnotherOneCreatedSmallIsRaised() {
        broker.another = now -> now == 0 ? 1 : now;

        String logged = ensure();

        assertEquals(List.of("look", "create 12", "look", "raise 12"), broker.asked);
        assertFalse(logged.contains("needs 12"), logged);
    }

    @Test
    void aTopicThatAnotherWorkerRaisedIsEnough() {
        broker.present = 1;
        broker.another = now -> 12;

        assertEquals("", ensure());
        assertEquals(List.of("look", "raise 12", "look"), broker.asked);
    }

    @Test
    void aRefusedRaiseSaysTheErrorAndHowManyRpkMustAdd() {
        broker.present = 5;
        broker.refusesTheChange = new TopicAuthorizationException("TEST not allowed");

        String logged = ensure();

        assertTrue(logged.contains("it has 5: TopicAuthorizationException: TEST not allowed"), logged);
        assertTrue(logged.contains("--alter --topic " + TOPIC + " --partitions 12"), logged);
        assertTrue(logged.contains("rpk topic add-partitions " + TOPIC + " --num 7"), logged);
    }

    @Test
    void aRefusedCreateSaysHowToCreateIt() {
        broker.refusesTheChange = new TopicAuthorizationException("TEST not allowed");

        String logged = ensure();

        assertTrue(logged.contains("--create --topic " + TOPIC + " --partitions 12"), logged);
        assertTrue(logged.contains("rpk topic create " + TOPIC + " -p 12"), logged);
    }

    /** rpk adds to a number that nobody knows here. */
    @Test
    void aRefusedLookNamesNoRpkCommand() {
        broker.refusesTheLook = new TopicAuthorizationException("TEST not allowed");

        String logged = ensure();

        assertTrue(logged.contains("--alter --topic " + TOPIC + " --partitions 12"), logged);
        assertFalse(logged.contains("rpk"), logged);
    }

    /** The broker says each time that it cannot, and the number stays too small. */
    @Test
    void aBrokerThatCannotTakeSoManyIsNotAskedForEver() {
        broker.present = 1;
        broker.refusesTheChange = new InvalidPartitionsException("TEST too many");

        String logged = ensure();

        assertTrue(logged.contains("InvalidPartitionsException: TEST too many"), logged);
        assertEquals(3, broker.asked.stream().filter("raise 12"::equals).count());
    }
}
