package dev.codespire.orchestrator.settings;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A setting that cannot be read never stops a repair: it reads the default. */
class CheckLogLimitReadTest {

    @Test
    void aFailedReadIsTheDefault() {
        CheckLogLimit limit = new CheckLogLimit();
        limit.settings = new AppSettingRepository() {
            @Override
            public Optional<String> getStrictly(String key) {
                throw new ReadFailed(key, new SQLException("TEST-unreachable"));
            }
        };
        assertEquals(CheckLogLimit.DEFAULT_KIB, limit.current());
    }
}
