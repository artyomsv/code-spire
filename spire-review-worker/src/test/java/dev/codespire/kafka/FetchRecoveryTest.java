package dev.codespire.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

class FetchRecoveryTest {
    private final TopicPartition partition = new TopicPartition("TEST-work", 0);
    private final FetchRecovery recovery = new FetchRecovery();
    private final AtomicBoolean left = new AtomicBoolean();

    @SuppressWarnings("unchecked")
    private final Consumer<String, String> reader = mock(Consumer.class);

    private void assigned(int generation, long position, long end) {
        when(reader.groupMetadata()).thenReturn(new ConsumerGroupMetadata("TEST-group", generation,
                "TEST-member", Optional.empty()));
        when(reader.assignment()).thenReturn(Set.of(partition));
        when(reader.position(partition, Duration.ZERO)).thenReturn(position);
        when(reader.endOffsets(Set.of(partition), Duration.ofMillis(250))).thenReturn(Map.of(partition, end));
    }

    private int sample(long seconds) {
        return recovery.sample(reader, Duration.ofSeconds(seconds).toNanos(), left::get);
    }

    @Test
    void emptyPollsUntilTheNextFetchIsReissuedWithoutAnEpochError() {
        assigned(1, 7, 7);
        assertEquals(0, sample(0));
        assigned(1, 7, 8);
        var stuck = new AtomicBoolean(true);
        doAnswer(call -> { stuck.set(false); return null; }).when(reader).seek(partition, 7L);
        var record = new ConsumerRecord<>("TEST-work", 0, 7L, "TEST-key", "TEST-permit");
        when(reader.poll(Duration.ZERO)).thenAnswer(call -> stuck.get() ? ConsumerRecords.empty()
                : new ConsumerRecords<>(Map.of(partition, List.of(record)), Map.of()));

        for (int second = 5; second < 15; second++) {
            assertTrue(reader.poll(Duration.ZERO).isEmpty());
            assertEquals(0, sample(second));
        }
        assertEquals(1, sample(15));
        assertEquals(List.of(record), reader.poll(Duration.ZERO).records(partition));
        assertEquals(0, sample(30), "no loop even if position has not advanced yet");
        verify(reader).seek(partition, 7L);
        verify(reader, never()).commitSync();
        assigned(1, 8, 8);
        assertEquals(0, sample(35));
    }

    @Test
    void aNewOwnerProgressPauseOrLeaveInvalidatesTheOldObservation() {
        assigned(1, 1, 4);
        assertEquals(0, sample(0));
        assigned(2, 1, 4);
        assertEquals(0, sample(10));
        assigned(2, 2, 4);
        assertEquals(0, sample(20));
        when(reader.paused()).thenReturn(Set.of(partition));
        assertEquals(0, sample(30));
        when(reader.paused()).thenReturn(Set.of());
        assertEquals(0, sample(40));
        when(reader.assignment()).thenReturn(Set.of());
        assertEquals(0, sample(50));
        assigned(2, 2, 4);
        assertEquals(0, sample(60));
        left.set(true);
        assertEquals(0, sample(70));
        verify(reader, never()).seek(eq(partition), anyLong());
    }
}
