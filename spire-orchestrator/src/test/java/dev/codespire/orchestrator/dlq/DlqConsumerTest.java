package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.codespire.orchestrator.dlq.DlqDelivery.deliver;
import static org.junit.jupiter.api.Assertions.*;

class DlqConsumerTest {
    private final List<DlqInsert> attempts = new ArrayList<>();
    private final DlqConsumer consumer = new DlqConsumer();

    DlqConsumerTest() {
        consumer.mapper = new ObjectMapper();
        consumer.repository = new DlqRepository() {
            @Override public void record(DlqInsert entry) {
                attempts.add(entry);
            }
        };
    }

    @Test void redeliveryKeepsThePersistedIdAndReplayFields() {
        deliver(consumer, "cs.dlq", 1, 23, "TEST-key");
        deliver(consumer, "cs.dlq", 1, 23, "TEST-key");

        var expected = new DlqInsert(UUID.fromString("4eb9cbfc-3f53-398e-92d0-b2a5382e93aa"),
                "TEST-key", "ReviewGenerated", "cs.results", "último", DlqDelivery.PAYLOAD);
        assertEquals(List.of(expected, expected), attempts);
    }

    @Test void identicalContentIsDistinctAtEveryOtherCoordinate() {
        deliver(consumer, "cs.dlq", 1, 23, "TEST-key");
        deliver(consumer, "cs.dlq", 1, 24, "TEST-key");
        deliver(consumer, "cs.dlq", 12, 23, "TEST-key");
        deliver(consumer, "cs.dlq", 12, 3, "TEST-key");
        deliver(consumer, "TEST-other", 1, 23, "TEST-key");
        assertEquals(5, attempts.stream().map(DlqInsert::id).distinct().count());
    }

    @Test void missingMetadataGetsAFreshIdPerMessage() {
        consumer.on(Message.of("raw")).toCompletableFuture().join();
        consumer.on(Message.of("raw")).toCompletableFuture().join();
        assertNotNull(attempts.get(0).id());
        assertNotNull(attempts.get(1).id());
        assertNotEquals(attempts.get(0).id(), attempts.get(1).id());
        assertEquals(new DlqInsert(attempts.get(0).id(), null, "", "cs.commands", null, "raw"), attempts.get(0));
    }
}
