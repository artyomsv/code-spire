package dev.codespire.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.FencedLeaderEpochException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;

class BacklogTest {
    private final AtomicLong clock = new AtomicLong();
    private final DeliveryTracker tracker = new DeliveryTracker(clock::get);
    private final TopicPartition partition = new TopicPartition("TEST-topic", 1);
    private final FetchRecovery recovery = new FetchRecovery();
    @SuppressWarnings("unchecked")
    private final Consumer<Object, Object> reader = mock(Consumer.class);

    private void assigned(int generation) {
        when(reader.groupMetadata()).thenReturn(new ConsumerGroupMetadata("TEST-group", generation,
                "TEST-member", Optional.empty()));
        when(reader.assignment()).thenReturn(Set.of(partition));
        when(reader.position(partition, Duration.ZERO)).thenReturn(7L);
    }

    private void sample() {
        recovery.sample(reader, clock.get(), () -> false, tracker);
    }

    private DeliveryTracker.Candidate waiting() {
        var token = tracker.update(Map.of(partition, 7L)).get(partition);
        tracker.confirmed(partition, token, true);
        return token;
    }

    private boolean stalled() {
        var result = new HashMap<String, Long>();
        tracker.stalls(result);
        return !result.isEmpty();
    }

    @Test
    void repeatedEmptyPollsAndFailedRefreshesCannotMoveTheDeadline() throws Exception {
        assigned(1);
        when(reader.endOffsets(anySet(), any(Duration.class))).thenReturn(Map.of(partition, 8L));
        doThrow(new TimeoutException("TEST")).when(reader).seek(partition, 7L);
        var confirmed = new CompletableFuture<Void>();
        var observed = new DeliveryTracker(clock::get, (settings, snapshot, result) -> {
            result.accept(partition, snapshot.get(partition), true);
            confirmed.complete(null);
        });
        Runnable tick = () -> recovery.sample(reader, clock.get(), () -> false, observed);
        tick.run();
        confirmed.get(5, TimeUnit.SECONDS);
        for (int second = 10; second <= 70; second += 5) {
            clock.set(Duration.ofSeconds(second).toNanos());
            observed.onConsume(ConsumerRecords.empty());
            assertThrows(TimeoutException.class, tick::run);
            var stalls = new HashMap<String, Long>();
            observed.stalls(stalls);
            assertEquals(second < 60, stalls.isEmpty());
        }
        when(reader.endOffsets(anySet(), any(Duration.class))).thenReturn(Map.of(partition, 7L));
        tick.run();
        var cleared = new HashMap<String, Long>();
        observed.stalls(cleared);
        assertTrue(cleared.isEmpty());
    }

    @Test
    void failedSamplesAndCommitsAreNotProgressButOwnershipLossInvalidatesEvenLateCallbacks() {
        assigned(1);
        when(reader.endOffsets(anySet(), any(Duration.class))).thenReturn(Map.of(partition, 7L))
                .thenThrow(new TimeoutException("TEST-unavailable"));
        sample();
        clock.set(Duration.ofDays(1).toNanos());
        assertFalse(stalled());
        var first = waiting();
        clock.addAndGet(BacklogHealth.TIMEOUT);
        assertThrows(TimeoutException.class, this::sample);
        tracker.onCommit(Map.of(partition, new OffsetAndMetadata(7L)));
        assertTrue(stalled());
        assigned(2);
        assertThrows(TimeoutException.class, this::sample);
        assertFalse(stalled());
        waiting();
        tracker.confirmed(partition, first, false);
        clock.addAndGet(BacklogHealth.TIMEOUT);
        assertTrue(stalled());
        when(reader.paused()).thenReturn(Set.of(partition));
        sample();
        assertFalse(stalled());
        when(reader.assignment()).thenReturn(Set.of());
        sample();
        tracker.confirmed(partition, first, true);
        clock.addAndGet(BacklogHealth.TIMEOUT);
        assertFalse(stalled());
    }

    @Test
    void anEpochFailureFollowedByDeliveryAndLongProcessingNeverSeeksOrFails() {
        assigned(1);
        when(reader.endOffsets(anySet(), any(Duration.class)))
                .thenThrow(new FencedLeaderEpochException("TEST")).thenReturn(Map.of(partition, 10L));
        assertThrows(FencedLeaderEpochException.class, this::sample);
        var token = waiting();
        tracker.onConsume(new ConsumerRecords<>(Map.of(partition, List.of(
                new ConsumerRecord<>("TEST-topic", 1, 7, new Object(), new Object()))), Map.of()));
        tracker.confirmed(partition, token, true);
        sample();
        clock.set(Duration.ofMinutes(30).toNanos());
        sample();
        verify(reader, never()).seek(eq(partition), anyLong());
        assertFalse(stalled());
        tracker.onCommit(Map.of(partition, new OffsetAndMetadata(7)));
        assertTrue(tracker.busy(partition));
        tracker.onCommit(Map.of(partition, new OffsetAndMetadata(8)));
        assertFalse(tracker.busy(partition));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aProbeMustFindARecordEvenAcrossHolesAndMayClearOnlyAfterTraversingTheGap() {
        var config = ReadableRecords.settings(Map.of("client.id", "TEST", "isolation.level", "read_committed",
                "group.id", "TEST", "group.instance.id", "TEST", "interceptor.classes", "TEST"));
        assertEquals("read_committed", config.get("isolation.level"));
        assertEquals(false, config.get("enable.auto.commit"));
        for (String key : List.of("group.id", "group.instance.id", "interceptor.classes")) {
            assertFalse(config.containsKey(key));
        }
        Consumer<byte[], byte[]> probe = mock(Consumer.class);
        when(probe.endOffsets(anySet(), any(Duration.class))).thenReturn(Map.of(partition, 10L));
        when(probe.position(partition, Duration.ZERO)).thenReturn(8L, 10L);
        var batch = new ConsumerRecords<byte[], byte[]>(Map.of(partition, List.of(
                new ConsumerRecord<>("TEST-topic", 1, 9L, new byte[0], new byte[0]))), Map.of());
        when(probe.poll(any(Duration.class))).thenReturn(ConsumerRecords.empty()).thenReturn(batch)
                .thenReturn(ConsumerRecords.empty());
        var snapshot = tracker.update(Map.of(partition, 7L));
        ReadableRecords.read(probe, snapshot, tracker::confirmed);
        clock.set(BacklogHealth.TIMEOUT);
        assertTrue(stalled());
        ReadableRecords.read(probe, snapshot, tracker::confirmed);
        assertFalse(stalled());
        verify(probe, times(2)).seek(partition, 7L);
        verify(probe, never()).commitSync();
    }
}
