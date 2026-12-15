package dev.codespire.runworker;

import org.junit.jupiter.api.Test;

import java.time.Duration;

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

    @Test
    void theDefaultsStart() {
        assertDoesNotThrow(() -> HeartbeatLiveness.verify(HeartbeatLivenessTest.LIMIT, STALE_AFTER, SHUTDOWN_BUDGET));
    }

    @Test
    void aZeroLimitIsRefusedNamingItsVariable() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(Duration.ZERO, STALE_AFTER, SHUTDOWN_BUDGET));

        assertTrue(refused.getMessage().contains(HeartbeatLiveness.LIMIT_VARIABLE), refused.getMessage());
    }

    @Test
    void aNegativeLimitIsRefused() {
        assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(Duration.ofSeconds(-1), STALE_AFTER, SHUTDOWN_BUDGET));
    }

    @Test
    void aLimitThatEndsTheWorkerAtTheStaleHorizonIsRefusedWithTheArithmetic() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> HeartbeatLiveness.verify(FIRST_TOO_LONG, STALE_AFTER, SHUTDOWN_BUDGET));

        assertTrue(refused.getMessage().contains("= 600s"), refused.getMessage());
        assertTrue(refused.getMessage().contains("SPIRE_RUN_SHUTDOWN_BUDGET"), refused.getMessage());
        assertTrue(refused.getMessage().contains("SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS"), refused.getMessage());
    }

    @Test
    void aLimitOneSecondShorterStarts() {
        Duration limit = FIRST_TOO_LONG.minusSeconds(1);

        assertDoesNotThrow(() -> HeartbeatLiveness.verify(limit, STALE_AFTER, SHUTDOWN_BUDGET));
    }

    @Test
    void theShutdownBudgetCounts() {
        Duration limit = FIRST_TOO_LONG.minusSeconds(1);
        Duration longerBudget = SHUTDOWN_BUDGET.plusSeconds(1);

        assertThrows(IllegalStateException.class, () -> HeartbeatLiveness.verify(limit, STALE_AFTER, longerBudget));
    }

    @Test
    void theStartupEventRunsTheRefusal() {
        HeartbeatLiveness liveness = HeartbeatLivenessTest.unstarted();
        liveness.limit = Duration.ZERO;

        assertThrows(IllegalStateException.class, () -> liveness.check(null));
    }
}
