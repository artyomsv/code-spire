package dev.codespire.orchestrator.settings;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** No row is the defaults; a row that cannot be read or used starts nothing, because a restart can be paid for. */
class AutomaticRestartSettingsTest {

    private static final String STORED =
            "{\"skipped\":false,\"failed\":true,\"intervalMinutes\":30,\"windowHours\":12,\"maximum\":5}";

    @Test
    void noRowIsTheDefaults() {
        assertEquals(Optional.of(new AutomaticRestart(true, true, 15, 24, 3)), over(null).current());
        assertFalse(over(null).damaged());
    }

    @Test
    void aStoredRowIsRead() {
        assertEquals(Optional.of(new AutomaticRestart(false, true, 30, 12, 5)), over(STORED).current());
        assertFalse(over(STORED).damaged());
    }

    @Test
    void aDamagedRowStartsNothingAndIsFlagged() {
        for (String damaged : new String[] {"TEST-abc", "{}", "null", STORED.replace("30", "4"),
                STORED.replace("30", "30.5"), STORED.replace("\"maximum\":5", "\"maximum\":11"),
                STORED.replace("\"failed\":true,", "")}) {
            assertTrue(over(damaged).current().isEmpty(), damaged);
            assertTrue(over(damaged).damaged(), damaged);
            assertEquals(AutomaticRestart.DEFAULT, over(damaged).orDefault(), damaged);
        }
    }

    @Test
    void aFailedReadStartsNothing() {
        AutomaticRestartSettings settings = new AutomaticRestartSettings();
        settings.settings = new AppSettingRepository() {
            @Override
            public Optional<String> getStrictly(String key) {
                throw new ReadFailed(key, new SQLException("TEST-unreachable"));
            }
        };
        assertTrue(settings.current().isEmpty());
    }

    @Test
    void everyBoundIsRefusedOutsideIt() {
        assertEquals(Optional.of(AutomaticRestart.INTERVAL_REFUSED), refusal(4, 24, 3));
        assertEquals(Optional.of(AutomaticRestart.INTERVAL_REFUSED), refusal(1441, 168, 3));
        assertEquals(Optional.of(AutomaticRestart.WINDOW_REFUSED), refusal(15, 0, 3));
        assertEquals(Optional.of(AutomaticRestart.WINDOW_REFUSED), refusal(15, 169, 3));
        assertEquals(Optional.of(AutomaticRestart.MAXIMUM_REFUSED), refusal(15, 24, 0));
        assertEquals(Optional.of(AutomaticRestart.MAXIMUM_REFUSED), refusal(15, 24, 11));
        assertEquals(Optional.of(AutomaticRestart.INTERVAL_PAST_WINDOW), refusal(61, 1, 3));
        assertEquals(Optional.empty(), refusal(60, 1, 1));
        assertEquals(Optional.empty(), refusal(1440, 168, 10));
    }

    @Test
    void aSavedValueIsReadBackAndARefusedOneIsNeverStored() {
        Map<String, String> rows = new HashMap<>();
        AutomaticRestartSettings settings = new AutomaticRestartSettings();
        settings.settings = new AppSettingRepository() {
            @Override
            public void set(String key, String value) {
                rows.put(key, value);
            }

            @Override
            public Optional<String> getStrictly(String key) {
                return Optional.ofNullable(rows.get(key));
            }
        };
        AutomaticRestart saved = new AutomaticRestart(false, false, 45, 2, 1);
        settings.set(saved);
        assertEquals(Optional.of(saved), settings.current());
        assertThrows(IllegalArgumentException.class, () -> settings.set(new AutomaticRestart(true, true, 1, 24, 3)));
        assertEquals(Optional.of(saved), settings.current());
    }

    private static Optional<String> refusal(int interval, int window, int maximum) {
        return new AutomaticRestart(true, true, interval, window, maximum).refusal();
    }

    private static AutomaticRestartSettings over(String row) {
        AutomaticRestartSettings settings = new AutomaticRestartSettings();
        settings.settings = ReviewDiffLimitReadTest.holding(row);
        return settings;
    }
}
