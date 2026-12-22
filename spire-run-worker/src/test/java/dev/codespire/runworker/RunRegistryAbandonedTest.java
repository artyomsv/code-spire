package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Which runs a stop leaves as they are. */
class RunRegistryAbandonedTest {

    private static final String RUN = "TEST-run";

    private final RunRegistry registry = new RunRegistry();

    @Test
    void nothingIsLeftWhileTheWorkerRuns() {
        assertFalse(registry.isAbandoned(RUN));
    }

    @Test
    void aStopLeavesARunThatItDoesNotAnswerFor() {
        registry.stop();

        assertTrue(registry.isAbandoned(RUN));
    }

    @Test
    void aRunThatEndsWithTheWorkerIsNotLeft() {
        registry.begin(RUN);
        registry.stop();

        assertFalse(registry.isAbandoned(RUN));
    }
}
