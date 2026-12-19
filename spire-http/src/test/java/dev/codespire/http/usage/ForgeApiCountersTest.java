package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiCountersTest {

    private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");
    private static final Instant T1 = T0.plusSeconds(10);
    private static final Instant T2 = T0.plusSeconds(20);
    private static final Instant RESET = Instant.ofEpochSecond(1797000000L);
    private static final String MOLE = "scm|api.github.com|12345";
    private static final String UNKNOWN = "unidentified|api.github.com";
    private static final String PULL = "/repos/{}/{}/pulls/{}";

    private final ForgeApiCounters counters = new ForgeApiCounters(T0);

    private static LimitSnapshot core(long remaining, Instant observedAt) {
        return new LimitSnapshot("core", 5000, remaining, 5000 - remaining, RESET, observedAt);
    }

    private static ForgeApiCall call(String source, String template, int status, boolean limited,
                                     LimitSnapshot snapshot, Instant at) {
        return new ForgeApiCall(source, "GET", template, status, limited, snapshot, limited ? 60 : null, at);
    }

    @Test
    void callsOfOneTypeAreOneCount() {
        counters.observed(call(MOLE, PULL, 200, false, null, T1));
        counters.observed(call(MOLE, PULL, 201, false, null, T1));
        counters.observed(call(MOLE, PULL, 403, true, null, T1));

        ForgeApiWindow window = counters.drain(T2);

        assertEquals(T0, window.start());
        assertEquals(T2, window.end());
        assertEquals(List.of(new ForgeApiWindow.Count(MOLE, "GET", PULL, "2xx", 2, 0),
                new ForgeApiWindow.Count(MOLE, "GET", PULL, "4xx", 1, 1)), window.counts());
    }

    @Test
    void aDrainEmptiesTheCounters() {
        counters.observed(call(MOLE, PULL, 200, false, core(4990, T1), T1));
        counters.drain(T1);

        ForgeApiWindow second = counters.drain(T2);

        assertTrue(second.isEmpty());
        assertEquals(T1, second.start());
    }

    @Test
    void aRequestWithNoResponseHasTheStatusClassNone() {
        counters.observed(call(MOLE, PULL, 0, false, null, T1));

        assertEquals("none", counters.drain(T2).counts().getFirst().statusClass());
    }

    @Test
    void theNewestSnapshotOfABucketStays() {
        counters.observed(call(MOLE, PULL, 200, false, core(4000, T2), T2));
        counters.observed(call(MOLE, PULL, 200, false, core(4990, T1), T1));

        List<ForgeApiWindow.Limit> limits = counters.drain(T2).limits();

        assertEquals(List.of(new ForgeApiWindow.Limit(MOLE, core(4000, T2))), limits);
    }

    @Test
    void anUnidentifiedSourceKeepsCountsAndNoSnapshot() {
        counters.observed(call(UNKNOWN, PULL, 200, false, core(4990, T1), T1));

        ForgeApiWindow window = counters.drain(T2);

        assertEquals(1, window.counts().getFirst().calls());
        assertTrue(window.limits().isEmpty());
    }

    @Test
    void typesPastTheCapAreCountedAsOther() {
        for (int i = 0; i < ForgeApiCounters.MAX_TYPES + 5; i++) {
            counters.observed(call(MOLE, "/t" + i, 200, false, null, T1));
        }

        List<ForgeApiWindow.Count> counts = counters.drain(T2).counts();

        assertEquals(ForgeApiCounters.MAX_TYPES + 1, counts.size());
        ForgeApiWindow.Count other = counts.getLast();
        assertEquals(ForgeApiCounters.OTHER, other.pathTemplate());
        assertEquals(5, other.calls());
    }

    @Test
    void aRestoredWindowIsCarriedByTheNextDrain() {
        counters.observed(call(MOLE, PULL, 200, false, core(4990, T1), T1));
        counters.observed(call(MOLE, PULL, 403, true, core(0, T1), T1));
        ForgeApiWindow failed = counters.drain(T1);

        counters.restore(failed);
        counters.observed(call(MOLE, PULL, 200, false, null, T2));
        ForgeApiWindow next = counters.drain(T2);

        assertEquals(T0, next.start());
        assertEquals(2, next.counts().getFirst().calls());
        assertEquals(failed.limits(), next.limits());
        assertEquals(failed.refusals(), next.refusals());
    }

    @Test
    void aSpentBucketIsRefusedUnderItsNameWithItsReset() {
        counters.observed(call(MOLE, PULL, 403, true, core(0, T1), T1));

        assertEquals(List.of(new ForgeApiWindow.Refusal(MOLE, "core", T1, 60, RESET)),
                counters.drain(T2).refusals());
    }

    @Test
    void aRefusalWithRequestsLeftIsASecondaryLimit() {
        counters.observed(call(MOLE, PULL, 403, true, core(4000, T1), T1));

        ForgeApiWindow.Refusal refusal = counters.drain(T2).refusals().getFirst();

        assertEquals(ForgeApiCounters.UNKNOWN_RESOURCE, refusal.resource());
        assertNull(refusal.resetAt());
        assertEquals(60, refusal.retryAfterSeconds());
    }

    @Test
    void aRefusalWithNoBucketIsASecondaryLimit() {
        counters.observed(call(MOLE, PULL, 429, true, null, T1));

        assertEquals(List.of(new ForgeApiWindow.Refusal(MOLE, ForgeApiCounters.UNKNOWN_RESOURCE, T1, 60, null)),
                counters.drain(T2).refusals());
    }

    @Test
    void theNewestRefusalOfABucketStays() {
        counters.observed(call(MOLE, PULL, 429, true, null, T2));
        counters.observed(call(MOLE, PULL, 429, true, null, T1));

        assertEquals(T2, counters.drain(T2).refusals().getFirst().refusedAt());
    }
}
