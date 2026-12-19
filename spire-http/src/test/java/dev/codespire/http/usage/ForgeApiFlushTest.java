package dev.codespire.http.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiFlushTest {

    /** In the past on purpose: a flush drains at the real time, and a restored window must still start here. */
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant RESET = T0.plusSeconds(3600);
    private static final String SOURCE = "scm|api.example.invalid|TEST-100";
    private static final String PULL = "/repos/{}/{}/pulls/{}";
    private static final String INSTANCE = "TEST-service-1";

    private final ForgeApiCounters counters = new ForgeApiCounters(T0);
    private final ForgeApiFlush flush = new ForgeApiFlush(counters, INSTANCE);
    private final List<ForgeApiUsageReported> sent = new ArrayList<>();

    private static ForgeApiCall answered() {
        return new ForgeApiCall(SOURCE, "GET", PULL, 200, false,
                new LimitSnapshot("core", 5000, 4990, 10, RESET, T0), null, T0);
    }

    private static ForgeApiCall refused() {
        return new ForgeApiCall(SOURCE, "GET", PULL, 403, true,
                new LimitSnapshot("core", 5000, 0, 5000, RESET, T0), 60, T0);
    }

    @Test
    void nothingCountedPublishesNothing() {
        assertTrue(flush.flush(sent::add).isEmpty());

        assertTrue(sent.isEmpty());
    }

    @Test
    void countedCallsAreOneMessageOfThisInstance() {
        counters.observed(answered());
        counters.observed(answered());

        assertTrue(flush.flush(sent::add).isEmpty());

        assertEquals(1, sent.size());
        ForgeApiUsageReported message = sent.getFirst();
        assertEquals(INSTANCE, message.instanceId());
        assertEquals(T0, message.windowStart());
        assertEquals(List.of(new ForgeApiUsageReported.Count(SOURCE, "GET", PULL, "2xx", 2, 0)), message.counts());
    }

    @Test
    void aFailedPublishIsReturnedAndCarriedByTheNextMessage() {
        counters.observed(answered());
        counters.observed(answered());
        IllegalStateException brokerDown = new IllegalStateException("TEST-broker-down");

        Optional<RuntimeException> failure = assertDoesNotThrow(() -> flush.flush(message -> {
            throw brokerDown;
        }));
        flush.flush(sent::add);

        assertEquals(Optional.of(brokerDown), failure);
        assertEquals(1, sent.size());
        assertEquals(2, sent.getFirst().counts().getFirst().calls());
        assertEquals(T0, sent.getFirst().windowStart());
    }

    @Test
    void aMessageCopiesEveryFieldOfTheWindow() {
        counters.observed(refused());
        ForgeApiWindow window = counters.drain(T0.plusSeconds(60));

        ForgeApiUsageReported message = ForgeApiFlush.toMessage(INSTANCE, window);

        assertEquals(T0.plusSeconds(60), message.windowEnd());
        assertEquals(List.of(new ForgeApiUsageReported.Count(SOURCE, "GET", PULL, "4xx", 1, 1)), message.counts());
        assertEquals(List.of(new ForgeApiUsageReported.Limit(SOURCE, "core", 5000, 0, 5000, RESET, T0)),
                message.limits());
        assertEquals(List.of(new ForgeApiUsageReported.Refusal(SOURCE, "core", T0, 60, RESET)), message.refusals());
    }

    @Test
    void awaitingASendThatTheBrokerRefusedThrows() {
        CompletableFuture<Void> refused = CompletableFuture.failedFuture(new IllegalStateException("TEST-nack"));

        assertThrows(IllegalStateException.class, () -> ForgeApiFlush.await(refused));
        assertDoesNotThrow(() -> ForgeApiFlush.await(CompletableFuture.completedFuture(null)));
    }
}
