package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The shutdown budget and the wait for the run pools fit in the 60 s before the kill. */
class StopTimeTest {

    private static final StopTime.PoolStop SHIPPED = new StopTime.PoolStop(Duration.ofSeconds(5), Duration.ofSeconds(1));

    /** What the messaging library does when nothing sets the two values. */
    private static final StopTime.PoolStop LIBRARY = new StopTime.PoolStop(Duration.ofSeconds(60), Duration.ofSeconds(5));

    private static void starts(long budgetSeconds, StopTime.PoolStop... pools) {
        StopTime.verify(Duration.ofSeconds(budgetSeconds), List.of(pools));
    }

    @Test
    void theShippedValuesFit() {
        assertDoesNotThrow(() -> starts(45, SHIPPED, SHIPPED));
    }

    /** 52 + 5 + 1 + 1 = 59: the longest wait counts once, and every pool's interval counts. */
    @Test
    void theLargestBudgetIsFiftyTwoSeconds() {
        assertDoesNotThrow(() -> starts(52, SHIPPED, SHIPPED));

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> starts(53, SHIPPED, SHIPPED));
        assertTrue(refused.getMessage().contains("SPIRE_RUN_SHUTDOWN_BUDGET"), refused.getMessage());
    }

    /** 52.5 + 5 + 1 + 1 = 59.5: only the half second for the last status brings it to the kill. */
    @Test
    void theWaitForTheLastStatusCounts() {
        List<StopTime.PoolStop> pools = List.of(SHIPPED, SHIPPED);

        assertDoesNotThrow(() -> StopTime.verify(Duration.ofMillis(52_499), pools));
        assertThrows(IllegalStateException.class, () -> StopTime.verify(Duration.ofMillis(52_500), pools));
    }

    @Test
    void aPoolWithTheLibrarysOwnValuesIsRefused() {
        assertThrows(IllegalStateException.class, () -> starts(1, SHIPPED, LIBRARY));
    }
}
