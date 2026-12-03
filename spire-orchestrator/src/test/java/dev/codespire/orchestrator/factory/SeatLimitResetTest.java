package dev.codespire.orchestrator.factory;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SeatLimitResetTest {

    private static final Instant NOW = Instant.ofEpochSecond(1000);

    private static Instant of(Map<String, Double> numbers) {
        return SeatLimitReset.of(numbers, NOW, NOW);
    }

    @Test
    void aUsedUpWindowGivesItsReset() {
        assertEquals(Instant.ofEpochSecond(1060), of(Map.of(
                "x-codex-primary-used-percent", 100.0, "x-codex-primary-reset-after-seconds", 60.0)));
    }

    @Test
    void resetAtIsEpochSeconds() {
        assertEquals(Instant.ofEpochSecond(5000), of(Map.of(
                "x-codex-secondary-used-percent", 100.0, "x-codex-secondary-reset-at", 5000.0)));
    }

    @Test
    void bothWindowsUsedUpTakesTheLater() {
        assertEquals(Instant.ofEpochSecond(5000), of(Map.of(
                "x-codex-primary-used-percent", 100.0, "x-codex-primary-reset-after-seconds", 60.0,
                "x-codex-secondary-used-percent", 100.0, "x-codex-secondary-reset-at", 5000.0)));
    }

    @Test
    void aWindowNotUsedUpIsNotASource() {
        assertEquals(Instant.ofEpochSecond(1030), of(Map.of(
                "x-codex-primary-used-percent", 99.0, "x-codex-primary-reset-after-seconds", 60.0,
                "retry-after", 30.0)));
    }

    @Test
    void retryAfterMsBeforeRetryAfter() {
        assertEquals(Instant.ofEpochSecond(1002), of(Map.of("retry-after-ms", 2000.0, "retry-after", 30.0)));
    }

    @Test
    void aPastOrFarTimeFallsBack() {
        assertEquals(Instant.ofEpochSecond(1030), of(Map.of(
                "x-codex-primary-used-percent", 100.0, "x-codex-primary-reset-at", 500.0,
                "retry-after", 30.0)));
        double tooFar = Duration.ofDays(8).toSeconds() + 1;
        assertEquals(Instant.ofEpochSecond(1030), of(Map.of(
                "x-codex-primary-used-percent", 100.0, "x-codex-primary-reset-after-seconds", tooFar,
                "retry-after", 30.0)));
        assertNull(of(Map.of()));
    }

    @Test
    void anExtremeValueGivesNoTimeAndNeverThrows() {
        assertNull(of(Map.of("x-codex-primary-used-percent", 100.0,
                "x-codex-primary-reset-after-seconds", 999999999999.0, "retry-after", 999999999999.0)));
        assertNull(of(Map.of("retry-after-ms", 1e300, "retry-after", Double.MAX_VALUE)));
        assertNull(of(Map.of("x-codex-secondary-used-percent", 100.0,
                "x-codex-secondary-reset-at", Double.MAX_VALUE, "retry-after", Double.NaN)));
    }

    @Test
    void anExtremeValueFallsThroughToTheNextSource() {
        assertEquals(Instant.ofEpochSecond(1030), of(Map.of("retry-after-ms", 1e300, "retry-after", 30.0)));
    }
}
