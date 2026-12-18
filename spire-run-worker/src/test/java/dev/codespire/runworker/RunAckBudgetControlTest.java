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
    /** What application.yml ships for run-control-in, read from the file: a lower number there must fail here. */
    private static final Duration SHIPPED = shipped();

    private static Duration shipped() {
        try (java.io.InputStream in = RunAckBudget.class.getResourceAsStream("/application.yml")) {
            String yaml = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            java.util.regex.Matcher age = java.util.regex.Pattern
                    .compile("\\n {6}run-control-in:\\R(?: {7,}.*\\R| *\\R)*? +unprocessed-record-max-age:\\R +ms: (\\d+)")
                    .matcher(yaml);
            if (!age.find()) {
                throw new IllegalStateException("application.yml has no record age for run-control-in");
            }
            return Duration.ofMillis(Long.parseLong(age.group(1)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("application.yml could not be read", e);
        }
    }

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

    /** An arm whose publisher has no window of its own keeps the control floor it had: less than the allowance alone. */
    @Test
    void anArmWithNoWindowAsksForNothing() {
        assertDoesNotThrow(() -> RunAckBudget.verifyPublication(Duration.ZERO, Duration.ofMinutes(1)));
    }
}
