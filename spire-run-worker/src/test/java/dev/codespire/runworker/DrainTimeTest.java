package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** A drain is as long as the longest run, or there is none. */
class DrainTimeTest {

    private static final long LONGEST_RUN = 1000;

    private static void starts(long seconds) {
        DrainTime time = new DrainTime();
        time.seconds = seconds;
        time.budget = new RunAckBudget() {
            @Override
            Duration longestRun() {
                return Duration.ofSeconds(LONGEST_RUN);
            }
        };
        time.check(null);
    }

    @Test
    void noDrainIsAccepted() {
        assertDoesNotThrow(() -> starts(0));
    }

    @Test
    void theTimeOfTheLongestRunIsEnough() {
        assertDoesNotThrow(() -> starts(LONGEST_RUN));
    }

    @Test
    void oneSecondLessIsRefusedAndBothNumbersAreNamed() {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> starts(LONGEST_RUN - 1));

        assertTrue(refused.getMessage().contains("is 999s"), refused.getMessage());
        assertTrue(refused.getMessage().contains("runWorker.drainSeconds to 1000 or more"), refused.getMessage());
    }

    @Test
    void aWorkerThatIsRefusedHasTakenNoRun() throws NoSuchMethodException {
        Priority priority = DrainTime.class.getDeclaredMethod("check", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class);

        assertTrue(priority.value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
