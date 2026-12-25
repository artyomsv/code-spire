package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** A drain is as long as the longest run, or there is none. */
class DrainTimeTest {

    private static final long LONGEST_RUN = 1000;

    private static final Path CHART = Path.of(System.getProperty("spire.repoRoot"),
            "deploy/helm/spire/templates/run-worker.yaml");

    private static void starts(long seconds) {
        starts(seconds, Duration.ofSeconds(LONGEST_RUN));
    }

    private static void starts(long seconds, Duration longest) {
        DrainTime time = new DrainTime();
        time.seconds = seconds;
        time.budget = new RunAckBudget() {
            @Override
            Duration longestRun() {
                return longest;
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
    void aPartOfASecondCountsAsAWholeOne() {
        Duration longest = Duration.ofSeconds(LONGEST_RUN).plusMillis(500);

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> starts(LONGEST_RUN, longest));
        assertTrue(refused.getMessage().contains("runWorker.drainSeconds to 1001 or more"), refused.getMessage());
        assertDoesNotThrow(() -> starts(LONGEST_RUN + 1, longest));
    }

    /** The script would refuse it in the hook, and the old pod would stop at once with its runs. */
    @Test
    void moreThanTheScriptTakesIsRefused() throws IOException {
        assertDoesNotThrow(() -> starts(DrainTime.MOST));
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> starts(DrainTime.MOST + 1));

        assertTrue(refused.getMessage().contains("99999 or less"), refused.getMessage());
        assertTrue(Files.readString(DrainScriptTest.SCRIPT).contains("from 1 to " + DrainTime.MOST), "the script's limit");
        assertTrue(Files.readString(CHART).contains("from 0 to " + DrainTime.MOST + "."), "the chart's limit");
    }

    @Test
    void aWorkerThatIsRefusedHasTakenNoRun() throws NoSuchMethodException {
        Priority priority = DrainTime.class.getDeclaredMethod("check", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class);

        assertTrue(priority.value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
