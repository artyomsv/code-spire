package dev.codespire.orchestrator.dlq;

import dev.codespire.orchestrator.dlq.DlqRepository.Input;
import dev.codespire.orchestrator.dlq.DlqDelivery.Content;
import dev.codespire.orchestrator.dlq.DlqDelivery.Coordinates;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import static dev.codespire.orchestrator.dlq.DlqDelivery.deliver;
import static org.junit.jupiter.api.Assertions.*;

class DlqConsumerTest {
    private final List<Input> attempts = new ArrayList<>();
    private final DlqConsumer consumer = new DlqConsumer();

    private Consumer<Input> store = entry -> {};

    DlqConsumerTest() {
        consumer.retryWait = millis -> fail("Unexpected retry");
        consumer.repository = new DlqRepository() {
            @Override public void record(Input entry) {
                attempts.add(entry);
                store.accept(entry);
            }
        };
    }

    @Test void retriesTheSameDeliveryUntilStoredThenReturnsItsAck() {
        List<String> events = new ArrayList<>();
        List<Input> pending = new ArrayList<>();
        DlqDelivery delivery = new DlqDelivery(new Coordinates("cs.dlq", 1, 23), new Content("TEST-key")) {
            @Override public CompletionStage<Void> ack() {
                events.add("ack");
                return super.ack();
            }
        };
        failTwiceBeforeStoring(delivery, events, pending);
        consumer.retryWait = millis -> {
            assertEquals(5_000L, millis);
            assertEquals(0, delivery.acks);
            assertEquals(0, delivery.nacks);
            assertTrue(pending.isEmpty());
            events.add("wait");
        };

        assertSame(delivery.acknowledged, consumer.on(delivery));
        assertEquals(List.of("attempt", "wait", "attempt", "wait", "attempt", "ack"), events);
        assertEquals(List.of(new Input(UUID.fromString("61e2d3e9-b647-398f-a15b-0b57f7404d92"),
                "TEST-key", "último", DlqDelivery.PAYLOAD)), pending);
        assertEquals(1, delivery.acks);
        assertEquals(0, delivery.nacks);
    }

    private void failTwiceBeforeStoring(DlqDelivery delivery, List<String> events, List<Input> pending) {
        store = entry -> {
            events.add("attempt");
            assertSame(attempts.getFirst(), entry);
            assertEquals(0, delivery.acks);
            assertEquals(0, delivery.nacks);
            if (attempts.size() == 1) {
                throw new IllegalStateException(new SQLException("TEST-secret", "08006"));
            }
            if (attempts.size() == 2) {
                throw new IllegalStateException(new SQLTimeoutException("TEST-acquisition timeout"));
            }
            pending.add(entry);
        };
    }

    @Test void interruptedWaitLeavesDeliveryUnsettledForRedelivery() {
        DlqDelivery delivery = new DlqDelivery(new Coordinates("cs.dlq", 1, 23), new Content("TEST-key"));
        store = entry -> {
            if (attempts.size() == 1) {
                throw new IllegalStateException("TEST-unavailable");
            }
        };
        consumer.retryWait = millis -> { throw new InterruptedException(); };
        try {
            CompletionStage<Void> result = consumer.on(delivery);
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(result.toCompletableFuture().isDone());
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, attempts.size());
        assertEquals(0, delivery.acks);
        assertEquals(0, delivery.nacks);

        deliver(consumer, new Coordinates("cs.dlq", 1, 23), new Content("TEST-key"));
        assertEquals(2, attempts.size());
        assertEquals(attempts.getFirst(), attempts.getLast());
    }

    @Test void keepsRetryingUnclassifiedFailuresWithoutExhaustingABudget() {
        store = entry -> {
            if (attempts.size() <= 100) {
                throw new IllegalStateException("TEST-unavailable");
            }
        };
        List<Long> waits = new ArrayList<>();
        consumer.retryWait = millis -> waits.add(millis);
        consumer.on(Message.of("raw")).toCompletableFuture().join();
        assertEquals(101, attempts.size());
        assertTrue(attempts.stream().allMatch(entry -> entry == attempts.getFirst()));
        assertEquals(100, waits.size());
        assertTrue(waits.stream().allMatch(millis -> millis > 0));
    }

    @Test void confirmedRejectionEndsRetriesAndLetsTheNextRecordThrough() {
        store = entry -> {
            if (attempts.size() == 1) {
                throw new IllegalStateException("TEST-unavailable");
            }
            if (attempts.size() == 2) {
                throw new IllegalStateException(new SQLException("TEST-secret", "22021"));
            }
        };
        List<Integer> waits = new ArrayList<>();
        consumer.retryWait = millis -> waits.add(attempts.size());
        deliver(consumer, new Coordinates("cs.dlq", 1, 23), new Content("TEST-key"));
        assertEquals(List.of(1), waits);
        assertEquals(2, attempts.size());
        deliver(consumer, new Coordinates("cs.dlq", 1, 24), new Content("TEST-key"));
        assertEquals(3, attempts.size());
        assertNotEquals(attempts.getFirst().id(), attempts.getLast().id());
    }

    @Test void followsWrappedJdbcNextExceptions() {
        SQLException wrapper = new SQLException("TEST-wrapper");
        wrapper.setNextException(new SQLException("TEST-secret", "22001"));
        DlqStorageFailure safe = new DlqStorageFailure(UUID.randomUUID(), wrapper, "TEST-data");
        assertTrue(DlqStorageFailure.diagnose(safe, "TEST-data").rejected());
        assertNull(safe.getCause());
        assertFalse(safe.toString().contains("TEST-"));
    }

    @Test void outagesAndAmbiguousFailuresAreNotContentRejections() {
        SQLException connection = new SQLException("TEST-connection", "08006");
        assertFalse(DlqStorageFailure.diagnose(new IllegalStateException(connection), "TEST-data").rejected());
        SQLTimeoutException timeout = new SQLTimeoutException("TEST-acquisition timeout");
        assertFalse(DlqStorageFailure.diagnose(new IllegalStateException(timeout), null).rejected());
        assertFalse(DlqStorageFailure.diagnose(new SQLException("TEST-other column", "23502"), "TEST-data").rejected());
        assertFalse(DlqStorageFailure.diagnose(new SQLException("TEST-constraint", "23505"), null).rejected());
        SQLException mixed = new SQLException("TEST-data", "22021");
        mixed.setNextException(connection);
        assertFalse(DlqStorageFailure.diagnose(mixed, "TEST-data").rejected());
    }

    @Test void missingOrMalformedSqlStatesDoNotExposeErrorDetails() {
        SQLTimeoutException timeout = new SQLTimeoutException("TEST-secret");
        assertEquals(" exception=java.sql.SQLTimeoutException SQLSTATE=unknown",
                DlqStorageFailure.diagnose(new IllegalStateException(timeout), null).details());
        SQLException invalid = new SQLException("TEST-secret", "TEST-private");
        assertEquals(" exception=java.sql.SQLException SQLSTATE=unknown",
                DlqStorageFailure.diagnose(invalid, null).details());
    }

    @Test void statelessChainedErrorDoesNotHideConfirmedRejection() {
        SQLException rejection = new SQLException("TEST-secret", "22001");
        rejection.setNextException(new SQLException("TEST-wrapper"));
        assertTrue(DlqStorageFailure.diagnose(rejection, "TEST-data").rejected());
    }

    @Test void redeliveryKeepsThePersistedIdAndReplayFields() {
        deliver(consumer, new Coordinates("cs.dlq", 1, 23), new Content("TEST-key"));
        deliver(consumer, new Coordinates("cs.dlq", 1, 23), new Content("TEST-key"));

        Input expected = new Input(UUID.fromString("61e2d3e9-b647-398f-a15b-0b57f7404d92"),
                "TEST-key", "último", DlqDelivery.PAYLOAD);
        assertEquals(List.of(expected, expected), attempts);
    }

    @Test void identicalContentIsDistinctAtEveryOtherCoordinate() {
        deliver(consumer, new Coordinates("cs.dlq", 1, 23), new Content("TEST-key"));
        deliver(consumer, new Coordinates("cs.dlq", 1, 24), new Content("TEST-key"));
        deliver(consumer, new Coordinates("cs.dlq", 12, 23), new Content("TEST-key"));
        deliver(consumer, new Coordinates("cs.dlq", 12, 3), new Content("TEST-key"));
        deliver(consumer, new Coordinates("TEST-other", 1, 23), new Content("TEST-key"));
        assertEquals(5, attempts.stream().map(Input::id).distinct().count());
    }

    @Test void recreatedTopicCanReuseAnOffsetWithALaterTimestamp() {
        Content content = new Content("TEST-key");
        deliver(consumer, new Coordinates("cs.dlq", 1, 23), content);
        deliver(consumer, new Coordinates("cs.dlq", 1, 23, 1_700_000_000_001L), content);
        assertNotEquals(attempts.getFirst().id(), attempts.getLast().id());
    }

    @Test void missingMetadataGetsAFreshIdPerMessage() {
        consumer.on(Message.of("raw")).toCompletableFuture().join();
        consumer.on(Message.of("raw")).toCompletableFuture().join();
        assertNotNull(attempts.get(0).id());
        assertNotNull(attempts.get(1).id());
        assertNotEquals(attempts.get(0).id(), attempts.get(1).id());
        assertEquals(new Input(attempts.get(0).id(), null, null, "raw"), attempts.get(0));
    }
}
