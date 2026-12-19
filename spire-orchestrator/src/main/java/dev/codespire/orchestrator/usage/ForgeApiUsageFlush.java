package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiWindow;
import dev.codespire.http.usage.LimitSnapshot;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Publishes what this instance counted of its forge API requests, once a minute and once more when it stops, on
 * {@code cs.forge-api-usage}. A window with nothing in it sends nothing. A window that could not be sent is added
 * back to the counters, so the next message carries it: only a crash loses counts, and at most one window of them.
 */
@ApplicationScoped
public class ForgeApiUsageFlush {

    /** This process, for as long as it lives: the receiver adds up the counts of different instances. */
    static final String INSTANCE_ID = "spire-orchestrator-" + UUID.randomUUID();

    private static final Logger LOG = Logger.getLogger(ForgeApiUsageFlush.class);
    private static final long ACK_TIMEOUT_SECONDS = 10;

    @Inject
    ForgeApiCounters counters;

    @Inject
    @Channel("forge-api-usage-out")
    Emitter<ForgeApiUsageReported> emitter;

    // Delayed: a first tick at startup can run before the outgoing channel is wired, and the emitter then fails.
    @Scheduled(every = "${spire.forge-api-usage.flush-interval:60s}", delayed = "30s",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void flush() {
        flush(this::send);
    }

    void onStop(@Observes ShutdownEvent event) {
        flush();
    }

    /** Never throws: a failed publish must not stop the scheduler or the shutdown. */
    void flush(Consumer<ForgeApiUsageReported> publisher) {
        ForgeApiWindow window = counters.drain(Instant.now());
        if (window.isEmpty()) {
            return;
        }
        try {
            publisher.accept(toMessage(INSTANCE_ID, window));
        } catch (RuntimeException unsent) {
            counters.restore(window);
            LOG.warnf(unsent, "Forge API usage was not published; it is sent again with the next window");
        }
    }

    static ForgeApiUsageReported toMessage(String instanceId, ForgeApiWindow window) {
        return new ForgeApiUsageReported(instanceId, window.start(), window.end(),
                window.counts().stream().map(count -> new ForgeApiUsageReported.Count(count.source(), count.method(),
                        count.pathTemplate(), count.statusClass(), count.calls(), count.limitedCalls())).toList(),
                window.limits().stream().map(limit -> limitOf(limit.source(), limit.snapshot())).toList(),
                window.refusals().stream().map(refusal -> new ForgeApiUsageReported.Refusal(refusal.source(),
                        refusal.resource(), refusal.refusedAt(), refusal.retryAfterSeconds(), refusal.resetAt()))
                        .toList());
    }

    private static ForgeApiUsageReported.Limit limitOf(String source, LimitSnapshot snapshot) {
        return new ForgeApiUsageReported.Limit(source, snapshot.resource(), snapshot.limit(), snapshot.remaining(),
                snapshot.used(), snapshot.resetAt(), snapshot.observedAt());
    }

    /** Waits for the broker's answer, so a failed send is known here and the window can be kept. */
    private void send(ForgeApiUsageReported message) {
        CompletableFuture<Void> acked = new CompletableFuture<>();
        emitter.send(Message.of(message,
                Metadata.of(OutgoingKafkaRecordMetadata.<String>builder().withKey(message.instanceId()).build()),
                () -> {
                    acked.complete(null);
                    return CompletableFuture.<Void>completedFuture(null);
                },
                failure -> {
                    acked.completeExceptionally(failure);
                    return CompletableFuture.<Void>completedFuture(null);
                }));
        try {
            acked.get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException unsent) {
            throw new IllegalStateException("The broker did not take the forge API usage message", unsent);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted publishing forge API usage", interrupted);
        }
    }
}
