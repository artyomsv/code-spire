package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The database counts whole seconds, and a limit of nothing would end every wait at once. */
class WorkHostWaitSettingTest {

    @Test
    void aLimitThatIsNotWholeSecondsRefusesStartup() {
        WorkHostWait wait = new WorkHostWait();
        for (Duration limit : List.of(Duration.ZERO, Duration.ofMinutes(-1), Duration.ofMillis(500), Duration.ofMillis(90_500))) {
            wait.limit = limit;
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> wait.check(null));
            assertTrue(refused.getMessage().contains("SPIRE_FACTORY_HOST_WAIT"));
        }
        wait.limit = Duration.ofSeconds(1);
        assertDoesNotThrow(() -> wait.check(null));
    }
}
