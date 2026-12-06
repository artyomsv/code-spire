package dev.codespire.orchestrator.settings;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Max repository agents per review: no row, a failed read and an invalid row all read as four, increment 1's fixed
 * cap, never as zero (which would drop every agent) and never as a lift. Zero, when stored, is kept.
 */
class ReviewMaxAgentsTest {

    @Test
    void noRowIsFour() {
        assertEquals(4, over(ReviewDiffLimitReadTest.holding(null)).current());
        assertEquals(new ReviewMaxAgents.Shown(null, false), over(ReviewDiffLimitReadTest.holding(null)).shown());
    }

    @Test
    void invalidRowIsFourAndWarns() {
        assertEquals(4, over(ReviewDiffLimitReadTest.holding("9x")).current());
        assertEquals(4, over(ReviewDiffLimitReadTest.holding("17")).current());
        assertEquals(new ReviewMaxAgents.Shown(null, true), over(ReviewDiffLimitReadTest.holding("9x")).shown());
    }

    @Test
    void readFailureIsFour() {
        assertEquals(4, over(unreachableRepository()).current());
    }

    @Test
    void zeroIsKept() {
        assertEquals(0, over(ReviewDiffLimitReadTest.holding("0")).current());
        assertEquals(new ReviewMaxAgents.Shown(0, false), over(ReviewDiffLimitReadTest.holding("0")).shown());
    }

    @Test
    void acceptsOnlyAWholeNumberFromZeroToSixteen() {
        assertTrue(ReviewMaxAgents.isAccepted(BigDecimal.ZERO));
        assertTrue(ReviewMaxAgents.isAccepted(BigDecimal.valueOf(16)));
        assertFalse(ReviewMaxAgents.isAccepted(BigDecimal.valueOf(17)));
        assertFalse(ReviewMaxAgents.isAccepted(BigDecimal.valueOf(-1)));
        assertFalse(ReviewMaxAgents.isAccepted(new BigDecimal("2.5")));
    }

    private static ReviewMaxAgents over(AppSettingRepository settings) {
        ReviewMaxAgents maxAgents = new ReviewMaxAgents();
        maxAgents.settings = settings;
        return maxAgents;
    }

    /** The real repository, whose every connection attempt fails as a database that is down does. */
    private static AppSettingRepository unreachableRepository() {
        AppSettingRepository settings = new AppSettingRepository();
        settings.dataSource = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    throw new SQLException("TEST-unreachable");
                });
        return settings;
    }
}
