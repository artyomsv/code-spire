package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** A permit's record waits on the control channel for its publisher, on an arm that runs one in a window of its own. */
class RunAckBudgetControlTest {
    /** The cluster arm's defaults: unit start 300 s, seal 60 s, publish 600 s. */
    private static final Duration CLUSTER_WINDOW = Duration.ofSeconds(960);
    /** What application.yml ships for run-control-in. */
    private static final Duration SHIPPED = Duration.ofMillis(1_500_000);

    @Test
    void theShippedAgeHoldsAPublicationAtTheClusterArmsDefaults() {
        assertDoesNotThrow(() -> RunAckBudget.verifyPublication(CLUSTER_WINDOW, SHIPPED));
    }

    @Test
    void theWindowAndTheAllowanceAreTheFloor() {
        Duration floor = CLUSTER_WINDOW.plus(RunAckBudget.ACK_ALLOWANCE);

        assertDoesNotThrow(() -> RunAckBudget.verifyPublication(CLUSTER_WINDOW, floor));
        IllegalStateException refusal = assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verifyPublication(CLUSTER_WINDOW, floor.minusMillis(1)));
        assertTrue(refusal.getMessage().contains(RunAckBudget.CONTROL_CHANNEL), refusal.getMessage());
    }

    /** An arm whose publisher has no window of its own keeps the control floor it had. */
    @Test
    void anArmWithNoWindowAsksForNothing() {
        assertDoesNotThrow(() -> RunAckBudget.verifyPublication(Duration.ZERO, Duration.ofMinutes(15)));
    }
}
