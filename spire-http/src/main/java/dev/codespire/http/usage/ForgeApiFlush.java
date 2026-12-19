package dev.codespire.http.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Turns what one service instance counted into one message and hands it to a publisher. A window with nothing in it
 * sends nothing. A window that could not be sent is added back to the counters, so the next message carries it: only
 * a crash loses counts, and at most one window of them. The one copy of this step for every service.
 */
public final class ForgeApiFlush {

    private static final long ACK_TIMEOUT_SECONDS = 10;

    private final ForgeApiCounters counters;
    private final String instanceId;

    public ForgeApiFlush(ForgeApiCounters counters, String instanceId) {
        this.counters = counters;
        this.instanceId = instanceId;
    }

    /**
     * Never throws: a failed publish must not stop a scheduler or a shutdown.
     *
     * @return the publisher's failure, for the caller to log; empty when the window was sent or was empty
     */
    public Optional<RuntimeException> flush(Consumer<ForgeApiUsageReported> publisher) {
        ForgeApiWindow window = counters.drain(Instant.now());
        if (window.isEmpty()) {
            return Optional.empty();
        }
        try {
            publisher.accept(toMessage(instanceId, window));
            return Optional.empty();
        } catch (RuntimeException unsent) {
            counters.restore(window);
            return Optional.of(unsent);
        }
    }

    /** Waits for the broker's answer to a send, so a failed send is known and its window can be kept. */
    public static void await(CompletionStage<Void> sent) {
        try {
            sent.toCompletableFuture().get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException unsent) {
            throw new IllegalStateException("The broker did not take the forge API usage message", unsent);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted publishing forge API usage", interrupted);
        }
    }

    public static ForgeApiUsageReported toMessage(String instanceId, ForgeApiWindow window) {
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
}
