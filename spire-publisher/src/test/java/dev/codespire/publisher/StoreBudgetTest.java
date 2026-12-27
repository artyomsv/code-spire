package dev.codespire.publisher;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two limits, and the one that ends first counts. */
class StoreBudgetTest {

    private static final long NOW = 1_000_000;
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC);

    @Test
    void aProcessThatStartedLateHasOnlyWhatIsLeftUntilTheCutoff() throws Exception {
        assertLeft(200, budget("540", String.valueOf(NOW + 200)));
    }

    /** A clock that is behind sees a cutoff that is far away. The seconds still hold. */
    @Test
    void aCutoffThatIsFarAwayGivesNoMoreThanTheSeconds() throws Exception {
        assertLeft(540, budget("540", String.valueOf(NOW + 100_000)));
        assertLeft(540, budget("540", ""));
    }

    @Test
    void aCutoffThatIsOverLeavesNothing() {
        assertThrows(StoreUnavailableException.class, () -> budget("540", String.valueOf(NOW)).left());
        assertThrows(StoreUnavailableException.class, () -> budget("540", "0").left());
    }

    @Test
    void whatIsNoNumberIsRefused() {
        for (String wrong : List.of("TEST", "1.5", "99999999999999999999")) {
            assertThrows(IllegalArgumentException.class, () -> budget(wrong, "1"));
            assertThrows(IllegalArgumentException.class, () -> budget("1", wrong));
        }
    }

    private static StoreBudget budget(String seconds, String until) {
        return StoreBudget.startedNow(Map.of(StoreBudget.VARIABLE, seconds, StoreBudget.UNTIL, until), CLOCK);
    }

    /** The test itself takes a moment, so a minute less is right too. */
    private static void assertLeft(long seconds, StoreBudget budget) throws StoreUnavailableException {
        Duration left = budget.left();
        assertTrue(left.toSeconds() <= seconds && left.toSeconds() > seconds - 60, left.toString());
    }
}
