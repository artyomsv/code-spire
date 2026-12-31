package dev.codespire.kafka;

import static org.mockito.Mockito.*;

import io.smallrye.mutiny.Uni;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import io.smallrye.reactive.messaging.kafka.KafkaConsumer;
import jakarta.enterprise.inject.Instance;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class FetchMonitorTest {
    @Test
    @SuppressWarnings("unchecked")
    void aQueuedSampleDoesNotEvenLookUpTheTrackerAfterLeave() {
        var monitor = new FetchMonitor();
        monitor.clients = mock(KafkaClientService.class);
        monitor.drain = mock(Instance.class);
        monitor.observer = mock(Instance.class);
        var drain = mock(FetchMonitor.Drain.class);
        when(monitor.drain.isResolvable()).thenReturn(true);
        when(monitor.drain.get()).thenReturn(drain);
        when(monitor.clients.getConsumerChannels()).thenReturn(Set.of("work"));
        KafkaConsumer<Object, Object> reader = mock(KafkaConsumer.class);
        when(monitor.clients.getConsumers("work")).thenReturn(List.of(reader));
        var pending = new CompletableFuture<Void>();
        when(reader.runOnPollingThread(any(Consumer.class))).thenAnswer(call -> {
            Consumer<org.apache.kafka.clients.consumer.Consumer<Object, Object>> callback = call.getArgument(0);
            return Uni.createFrom().completionStage(pending.thenRun(() -> callback.accept(null)));
        });
        monitor.check();
        verify(reader).runOnPollingThread(any(Consumer.class));
        when(drain.hasLeft("work")).thenReturn(true);
        pending.complete(null);
        verifyNoInteractions(monitor.observer);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBlockedReaderCannotQueueMoreSamplesOrHoldUpAnotherChannel() {
        var monitor = new FetchMonitor();
        monitor.clients = mock(KafkaClientService.class);
        monitor.drain = mock(Instance.class);
        monitor.observer = mock(Instance.class);
        when(monitor.drain.isResolvable()).thenReturn(true);
        var drain = mock(FetchMonitor.Drain.class);
        when(monitor.drain.get()).thenReturn(drain);
        when(drain.hasLeft("left")).thenReturn(true);
        when(monitor.clients.getConsumerChannels()).thenReturn(Set.of("left", "slow", "control"));
        KafkaConsumer<Object, Object> slow = mock(KafkaConsumer.class);
        KafkaConsumer<Object, Object> control = mock(KafkaConsumer.class);
        when(monitor.clients.getConsumers("slow")).thenReturn(List.of(slow));
        when(monitor.clients.getConsumers("control")).thenReturn(List.of(control));
        var pending = new CompletableFuture<Void>();
        when(slow.runOnPollingThread(any(Consumer.class))).thenReturn(Uni.createFrom().completionStage(pending));
        when(control.runOnPollingThread(any(Consumer.class))).thenReturn(Uni.createFrom().voidItem());

        monitor.check();
        monitor.check();
        verify(monitor.clients, never()).getConsumers("left");
        verify(slow).runOnPollingThread(any(Consumer.class));
        verify(control, times(2)).runOnPollingThread(any(Consumer.class));
        pending.completeExceptionally(new IllegalStateException("TEST unavailable"));
        monitor.check();
        verify(slow, times(2)).runOnPollingThread(any(Consumer.class));
    }
}
