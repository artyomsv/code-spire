package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

/** What the broker gives and takes, without a broker. {@link WorkPartitionsInTheGroupTest} has one. */
class WorkPartitionsTest {

    private final List<List<Integer>> told = new ArrayList<>();

    private final WorkPartitions partitions = partitions();

    private WorkPartitions partitions() {
        WorkPartitions made = new WorkPartitions();
        made.leases = new WorkspaceLeases();
        made.status = new RunWorkerStatusReporter() {
            @Override
            public synchronized void report() {
                told.add(made.now());
            }
        };
        return made;
    }

    private static List<TopicPartition> of(int... numbers) {
        return IntStream.of(numbers).mapToObj(number -> new TopicPartition("TEST-topic", number)).toList();
    }

    @Test
    void aGiftIsToldAndARevocationWaitsForTheNextGift() {
        assertFalse(partitions.wereAssigned());

        partitions.onPartitionsAssigned(null, of(5, 2));
        partitions.onPartitionsRevoked(null, of(5, 2));
        assertEquals(List.of(), partitions.now());
        partitions.onPartitionsAssigned(null, of(2));

        assertEquals(List.of(List.of(2, 5), List.of(2)), told);
        assertTrue(partitions.wereAssigned());
    }

    @Test
    void lostPartitionsAreGoneToo() {
        partitions.onPartitionsAssigned(null, of(1, 2));

        partitions.onPartitionsLost(null, of(1));

        assertEquals(List.of(2), partitions.now());
    }

    @Test
    void aGiftOfNothingIsNoPartition() {
        partitions.onPartitionsAssigned(null, of());

        assertFalse(partitions.wereAssigned());
    }

    /** It would reach the thread that polls, and the library then takes the rebalance for failed. */
    @Test
    void aStatusThatFailsDoesNotReachThePollingThread() {
        partitions.status = new RunWorkerStatusReporter() {
            @Override
            public synchronized void report() {
                throw new IllegalStateException("TEST-broker-text");
            }
        };

        String logged = LoggedText.of(WorkPartitions.class,
                () -> assertDoesNotThrow(() -> partitions.onPartitionsAssigned(null, of(1))));

        assertTrue(logged.contains("IllegalStateException"), logged);
        assertFalse(logged.contains("TEST-broker-text"), logged);

        assertEquals(List.of(1), partitions.now());
    }
}
