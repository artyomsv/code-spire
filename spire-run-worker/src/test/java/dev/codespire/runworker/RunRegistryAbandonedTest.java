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

    /** Its unit goes next, and without it nothing names the run: the stop waits for its report. */
    @Test
    void aRunWhoseResultIsDecidedIsWaitedForAndKeepsAUnitThatIsStillThere() {
        registry.decided(RUN);
        assertFalse(registry.keepsUnit(RUN), "a worker that does not stop removes the unit");

        registry.stop();

        assertFalse(registry.isAbandoned(RUN));
        assertTrue(registry.isReporting());
        assertTrue(registry.keepsUnit(RUN));
        registry.forget(RUN);
        assertFalse(registry.isReporting());
    }

    @Test
    void nothingBeginsOnceTheWorkerStops() {
        boolean[] isMade = {false};
        registry.stop();

        assertFalse(registry.unlessStopping(() -> isMade[0] = true));

        assertFalse(isMade[0]);
    }

    /** Else a stop could come after the look and before the step, and would take the step for one that is still to come. */
    @Test
    void aStopWaitsForAStepThatBegan() throws InterruptedException {
        Thread stop = new Thread(registry::stop, "TEST-stop");
        boolean[] isStoppingInTheStep = {true};

        assertTrue(registry.unlessStopping(() -> {
            stop.start();
            waitFor(stop, 500);
            isStoppingInTheStep[0] = registry.isStopping();
        }));

        assertFalse(isStoppingInTheStep[0]);
        stop.join(30_000);
        assertTrue(registry.isStopping());
    }

    private static void waitFor(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    void aRunThatEndsWithTheWorkerIsNotLeft() {
        registry.begin(RUN);
        registry.stop();

        assertFalse(registry.isAbandoned(RUN));
    }
}
