package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The shutdown budget and the wait for the run pools fit in the 60 s before the kill. */
class StopTimeTest {

    private static final StopTime.PoolStop SHIPPED = new StopTime.PoolStop(Duration.ofSeconds(5), Duration.ofSeconds(1));

    /** What the messaging library does when nothing sets the two values. */
    private static final StopTime.PoolStop LIBRARY = new StopTime.PoolStop(Duration.ofSeconds(60), Duration.ofSeconds(5));

    private static void starts(long budgetSeconds, StopTime.PoolStop... pools) {
        StopTime.verify(Duration.ofSeconds(budgetSeconds), StopTime.drainAnswer(0), List.of(pools));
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

        assertDoesNotThrow(() -> StopTime.verify(Duration.ofMillis(52_499), Duration.ZERO, pools));
        assertThrows(IllegalStateException.class, () -> StopTime.verify(Duration.ofMillis(52_500), Duration.ZERO, pools));
    }

    /** 49.5 + 0.5 + 5 + 1 + 1 + 3 = 60. The first test here holds that a worker with no drain keeps its 52 s. */
    @Test
    void theAnswerToADrainCountsWhenOneIsSet() {
        List<StopTime.PoolStop> pools = List.of(SHIPPED, SHIPPED);
        Duration answer = StopTime.drainAnswer(5640);

        assertDoesNotThrow(() -> StopTime.verify(Duration.ofMillis(49_499), answer, pools));
        assertThrows(IllegalStateException.class, () -> StopTime.verify(Duration.ofMillis(49_500), answer, pools));
    }

    /** 50 + 0.5 + 5 + 1 + 1 = 57.5, and the 3 s of the answer bring it over the 60. */
    @Test
    void theCheckItselfCountsTheAnswerToADrain() {
        assertDoesNotThrow(() -> withDrain(0).check(null));
        assertThrows(IllegalStateException.class, () -> withDrain(5640).check(null));
    }

    private static StopTime withDrain(long drainSeconds) {
        StopTime time = new StopTime();
        time.budget = Duration.ofSeconds(50);
        time.reviewTimeoutMs = SHIPPED.timeout().toMillis();
        time.reviewIntervalMs = SHIPPED.checkInterval().toMillis();
        time.buildTimeoutMs = SHIPPED.timeout().toMillis();
        time.buildIntervalMs = SHIPPED.checkInterval().toMillis();
        time.drainSeconds = drainSeconds;
        return time;
    }

    /** The library's own value is 10 s for each producer, one after the other. */
    @Test
    void theProducersDoNotWaitLongForABrokerThatIsAway() throws IOException {
        try (InputStream file = StopTime.class.getResourceAsStream("/application.yml")) {
            String settings = new String(file.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");

            assertTrue(settings.contains("\n    connector:\n      smallrye-kafka:\n        close-timeout: 2000\n"));
        }
    }

    @Test
    void aPoolWithTheLibrarysOwnValuesIsRefused() {
        assertThrows(IllegalStateException.class, () -> starts(1, SHIPPED, LIBRARY));
    }

    @Test
    void aWorkerThatIsRefusedHasTakenNoRun() throws NoSuchMethodException {
        Priority priority = StopTime.class.getDeclaredMethod("check", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class);

        assertTrue(priority.value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
