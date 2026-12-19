package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import dev.codespire.http.usage.ForgeApiCall;
import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiWindow;
import dev.codespire.http.usage.LimitSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiUsageFlushTest {

    /** In the past on purpose: a flush drains at the real time, and a restored window must still start here. */
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant RESET = T0.plusSeconds(3600);
    private static final String SOURCE = "scm|api.github.com|TEST-1";

    private final List<ForgeApiUsageReported> sent = new ArrayList<>();

    private static ForgeApiUsageFlush flushOver(ForgeApiCounters counters) {
        ForgeApiUsageFlush flush = new ForgeApiUsageFlush();
        flush.counters = counters;
        return flush;
    }

    private static ForgeApiCall call(boolean limited) {
        return new ForgeApiCall(SOURCE, "GET", "/repos/{}/{}/pulls/{}", limited ? 403 : 200, limited,
                new LimitSnapshot("core", 5000, limited ? 0 : 4990, limited ? 5000 : 10, RESET, T0),
                limited ? 60 : null, T0);
    }

    @Test
    void nothingCountedPublishesNothing() {
        flushOver(new ForgeApiCounters(T0)).flush(sent::add);

        assertTrue(sent.isEmpty());
    }

    @Test
    void countedCallsAreOneMessageOfThisInstance() {
        ForgeApiCounters counters = new ForgeApiCounters(T0);
        counters.observed(call(false));
        counters.observed(call(false));

        flushOver(counters).flush(sent::add);

        assertEquals(1, sent.size());
        ForgeApiUsageReported message = sent.getFirst();
        assertEquals(ForgeApiUsageFlush.INSTANCE_ID, message.instanceId());
        assertEquals(T0, message.windowStart());
        assertEquals(List.of(new ForgeApiUsageReported.Count(SOURCE, "GET", "/repos/{}/{}/pulls/{}", "2xx", 2, 0)),
                message.counts());
    }

    @Test
    void aFailedPublishIsCarriedByTheNextMessageAndNeverThrows() {
        ForgeApiCounters counters = new ForgeApiCounters(T0);
        counters.observed(call(false));
        counters.observed(call(false));
        ForgeApiUsageFlush flush = flushOver(counters);

        assertDoesNotThrow(() -> flush.flush(message -> {
            throw new IllegalStateException("TEST-broker-down");
        }));
        flush.flush(sent::add);

        assertEquals(1, sent.size());
        assertEquals(2, sent.getFirst().counts().getFirst().calls());
        assertEquals(T0, sent.getFirst().windowStart());
    }

    @Test
    void aMessageCopiesEveryFieldOfTheWindow() {
        ForgeApiCounters counters = new ForgeApiCounters(T0);
        counters.observed(call(true));
        ForgeApiWindow window = counters.drain(T0.plusSeconds(60));

        ForgeApiUsageReported message = ForgeApiUsageFlush.toMessage("TEST-instance", window);

        assertEquals("TEST-instance", message.instanceId());
        assertEquals(T0.plusSeconds(60), message.windowEnd());
        assertEquals(List.of(new ForgeApiUsageReported.Count(SOURCE, "GET", "/repos/{}/{}/pulls/{}", "4xx", 1, 1)),
                message.counts());
        assertEquals(List.of(new ForgeApiUsageReported.Limit(SOURCE, "core", 5000, 0, 5000, RESET, T0)),
                message.limits());
        assertEquals(List.of(new ForgeApiUsageReported.Refusal(SOURCE, "core", T0, 60, RESET)), message.refusals());
    }
}
