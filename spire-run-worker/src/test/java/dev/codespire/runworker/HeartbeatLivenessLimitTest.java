package dev.codespire.runworker;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static dev.codespire.runworker.HeartbeatLivenessTest.HEARTBEAT;
import static dev.codespire.runworker.HeartbeatLivenessTest.SHUTDOWN_BUDGET;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The worker refuses to start with a liveness limit that cannot end it before a sibling's watchdog reaps its units
 * (artyomsv/code-spire#555).
 */
class HeartbeatLivenessLimitTest {

    private static final Duration STALE_AFTER = Duration.ofSeconds(HeartbeatLivenessTest.STALE_AFTER_SECONDS);

    /** 600 - 60 probes - 45 budget - 60 grace: the first limit that no longer ends before the stale horizon. */
    private static final Duration FIRST_TOO_LONG = Duration.ofSeconds(435);

    /** The longest limit that starts with the default 30 s heartbeat. */
    private static final Duration LONGEST = FIRST_TOO_LONG.minusSeconds(1);

    /** A heartbeat the watchdog still allows at 600 s (a quarter of it), longer than the probes' 60 s. */
    private static final Duration SLOW_HEARTBEAT = Duration.ofSeconds(150);

    private static HeartbeatLiveness.Timings withLimit(Duration limit) {
        return new HeartbeatLiveness.Timings(limit, HEARTBEAT, SHUTDOWN_BUDGET);
    }

    @Test
    void theDefaultsStart() {
        assertDoesNotThrow(() -> HeartbeatLiveness.verify(withLimit(HeartbeatLivenessTest.LIMIT), STALE_AFTER));
    }

    @Test
    void aZeroLimitIsRefusedNamingItsVariable() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(withLimit(Duration.ZERO), STALE_AFTER));

        assertTrue(refused.getMessage().contains(HeartbeatLiveness.LIMIT_VARIABLE), refused.getMessage());
    }

    @Test
    void aNegativeLimitIsRefused() {
        assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(withLimit(Duration.ofSeconds(-1)), STALE_AFTER));
    }

    @Test
    void aLimitThatEndsTheWorkerAtTheStaleHorizonIsRefusedWithTheArithmetic() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(withLimit(FIRST_TOO_LONG), STALE_AFTER));

        assertTrue(refused.getMessage().contains("= 600s"), refused.getMessage());
        assertTrue(refused.getMessage().contains("SPIRE_RUN_SHUTDOWN_BUDGET"), refused.getMessage());
        assertTrue(refused.getMessage().contains("SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS"), refused.getMessage());
    }

    @Test
    void aLimitOneSecondShorterStarts() {
        assertDoesNotThrow(() -> HeartbeatLiveness.verify(withLimit(LONGEST), STALE_AFTER));
    }

    @Test
    void theShutdownBudgetCounts() {
        HeartbeatLiveness.Timings timings =
                new HeartbeatLiveness.Timings(LONGEST, HEARTBEAT, SHUTDOWN_BUDGET.plusSeconds(1));

        assertThrows(IllegalStateException.class, () -> HeartbeatLiveness.verify(timings, STALE_AFTER));
    }

    @Test
    void aHeartbeatSlowerThanTheProbesCountsInstead() {
        // Under Compose the self-exit looks once per heartbeat, so it may notice the limit one whole interval late:
        // 434 + 150 + 45 + 60 = 689 s, past the 600 s horizon, where a fixed 60 s gave 599 s.
        HeartbeatLiveness.Timings timings = new HeartbeatLiveness.Timings(LONGEST, SLOW_HEARTBEAT, SHUTDOWN_BUDGET);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(timings, STALE_AFTER));

        assertTrue(refused.getMessage().contains("SPIRE_RUN_LEASE_HEARTBEAT (150s)"), refused.getMessage());
    }

    @Test
    void theStartupEventRunsTheRefusal() {
        HeartbeatLiveness liveness = HeartbeatLivenessTest.unstarted();
        liveness.limit = Duration.ZERO;

        assertThrows(IllegalStateException.class, () -> liveness.check(null));
    }

    @Test
    void theStartupEventCountsTheConfiguredHeartbeat() {
        HeartbeatLiveness liveness = HeartbeatLivenessTest.unstarted();
        liveness.limit = LONGEST;
        liveness.heartbeatEvery = SLOW_HEARTBEAT;

        assertThrows(IllegalStateException.class, () -> liveness.check(null));
    }
}
