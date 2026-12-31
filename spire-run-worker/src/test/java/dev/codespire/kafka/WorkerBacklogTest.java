package dev.codespire.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.codespire.runworker.RunChannels;
import dev.codespire.runworker.WorkPartitions;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.MetricName;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkerBacklogTest {
    private static final String CHANNEL = "run-commands-in";
    private final TopicPartition first = new TopicPartition("TEST", 0);
    private final TopicPartition second = new TopicPartition("TEST", 1);
    private final AtomicLong clock = new AtomicLong();
    private final FetchRecovery recovery = new FetchRecovery();
    private final DeliveryTracker tracker = new DeliveryTracker(clock::get, (config, gaps, result) -> {});
    private final RunChannels channels = new RunChannels();
    @SuppressWarnings("unchecked")
    private final Consumer<Object, Object> reader = mock(Consumer.class);

    @BeforeEach
    void assigned() {
        tracker.configure(Map.of("client.id", "TEST-worker"));
        tracker.channel(CHANNEL, channels);
        var metric = new MetricName("TEST", "TEST", "", Map.of("client-id", "TEST-worker"));
        doReturn(Map.of(metric, mock(org.apache.kafka.common.Metric.class))).when(reader).metrics();
        when(reader.groupMetadata()).thenReturn(new ConsumerGroupMetadata("TEST", 1, "TEST", Optional.empty()));
        when(reader.assignment()).thenReturn(Set.of(first, second));
        when(reader.position(any(), eq(Duration.ZERO))).thenReturn(7L);
        when(reader.endOffsets(anySet(), any(Duration.class))).thenReturn(Map.of(first, 9L, second, 9L));
    }

    @AfterEach
    void close() {
        tracker.close();
    }

    private int sample() {
        return recovery.sample(reader, clock.get(), () -> channels.hasLeft(CHANNEL), tracker);
    }

    private Map<String, Long> stalls() {
        var result = new HashMap<String, Long>();
        tracker.stalls(result);
        return result;
    }

    @Test
    void longClaimAndQueuedWorkOnOnePartitionDoNotHideItsStalledSibling() {
        tracker.onConsume(new ConsumerRecords<>(Map.of(first, List.of(
                new ConsumerRecord<>("TEST", 0, 6, new Object(), new Object()))), Map.of()));
        assertEquals(0, sample());
        verify(reader).endOffsets(eq(Set.of(second)), any(Duration.class));
        var token = tracker.update(Map.of(second, 7L)).get(second);
        tracker.confirmed(second, token, true);
        clock.set(Duration.ofMinutes(90).toNanos()); // Inside the build lane's 105-minute acknowledgement budget.
        assertEquals(1, sample());
        verify(reader).seek(second, 7L);
        verify(reader, never()).seek(eq(first), anyLong());
        assertEquals(Map.of(CHANNEL + "/1", 5400L), stalls());
        tracker.onCommit(Map.of(first, new OffsetAndMetadata(7)));
        assertEquals(0, sample(), "first becomes eligible only now");
        assertFalse(tracker.busy(first));
    }

    @Test
    void aQuickReassignmentAtTheSamePositionRejectsTheDelayedProbeAndRestartsTheRetryWindow() {
        var listener = new WorkPartitions();
        var both = List.of(first, second);
        listener.onPartitionsAssigned(reader, both);
        assertEquals(0, sample());
        var positions = Map.of(first, 7L, second, 7L);
        var old = tracker.update(positions);
        tracker.confirmed(first, old.get(first), true);
        clock.set(BacklogHealth.TIMEOUT);
        assertFalse(stalls().isEmpty());
        listener.onPartitionsRevoked(reader, both);
        assertTrue(stalls().isEmpty());
        listener.onPartitionsAssigned(reader, both);
        tracker.confirmed(second, old.get(second), true);
        assertEquals(0, sample());
        var fresh = tracker.update(positions);
        assertNotSame(old.get(second), fresh.get(second));
        tracker.confirmed(second, old.get(second), true);
        tracker.confirmed(first, fresh.get(first), true);
        assertEquals(0, sample());
        clock.addAndGet(BacklogHealth.TIMEOUT);
        assertEquals(1, sample());
        assertEquals(Map.of(CHANNEL + "/0", 60L), stalls());
        verify(reader, never()).seek(eq(second), anyLong());
    }

    @Test
    void leaveDuringLookupSuppressesCachedStallsLateConfirmationAndSeekEvenBeforeInterceptorClose() {
        var drain = mock(FetchMonitor.Drain.class);
        tracker.channel(CHANNEL, drain);
        sample();
        var tokens = tracker.update(Map.of(first, 7L, second, 7L));
        tracker.confirmed(first, tokens.get(first), true);
        clock.set(BacklogHealth.TIMEOUT);
        assertFalse(stalls().isEmpty());
        when(reader.endOffsets(anySet(), any(Duration.class))).thenAnswer(call -> {
            when(drain.hasLeft(CHANNEL)).thenReturn(true);
            return Map.of(first, 9L, second, 9L);
        });
        assertEquals(0, recovery.sample(reader, clock.get(), () -> drain.hasLeft(CHANNEL), tracker));
        tracker.confirmed(second, tokens.get(second), true);
        assertNull(tokens.get(second).since);
        assertTrue(stalls().isEmpty());
        verify(reader, never()).seek(any(), anyLong());
        tracker.close();
        tracker.confirmed(second, tokens.get(second), true);
        assertNull(tokens.get(second).since);
    }
}
