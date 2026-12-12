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
 * The round limit (round-aware re-review slice 4): no row, a failed read and an invalid row all read as eight, the
 * default, never as no limit, since without one nothing guarantees a review loop ends. Zero, when stored, is kept.
 */
class ReviewRoundLimitTest {

    @Test
    void noRowIsEight() {
        assertEquals(8, over(ReviewDiffLimitReadTest.holding(null)).current());
        assertEquals(new ReviewRoundLimit.Shown(null, false), over(ReviewDiffLimitReadTest.holding(null)).shown());
    }

    @Test
    void aStoredLimitIsKept() {
        assertEquals(12, over(ReviewDiffLimitReadTest.holding("12")).current());
        assertEquals(new ReviewRoundLimit.Shown(12, false), over(ReviewDiffLimitReadTest.holding("12")).shown());
    }

    @Test
    void zeroIsKept() {
        assertEquals(0, over(ReviewDiffLimitReadTest.holding("0")).current());
    }

    @Test
    void anInvalidRowIsEightAndFlagged() {
        assertEquals(8, over(ReviewDiffLimitReadTest.holding("1")).current());
        assertEquals(8, over(ReviewDiffLimitReadTest.holding("21")).current());
        assertEquals(8, over(ReviewDiffLimitReadTest.holding("x")).current());
        assertEquals(new ReviewRoundLimit.Shown(null, true), over(ReviewDiffLimitReadTest.holding("x")).shown());
    }

    @Test
    void aReadFailureIsEight() {
        assertEquals(8, over(unreachableRepository()).current());
    }

    @Test
    void acceptsZeroAndTwoToTwenty() {
        assertTrue(ReviewRoundLimit.isAccepted(BigDecimal.ZERO));
        assertTrue(ReviewRoundLimit.isAccepted(BigDecimal.valueOf(2)));
        assertTrue(ReviewRoundLimit.isAccepted(BigDecimal.valueOf(20)));
        assertFalse(ReviewRoundLimit.isAccepted(BigDecimal.ONE));
        assertFalse(ReviewRoundLimit.isAccepted(BigDecimal.valueOf(21)));
        assertFalse(ReviewRoundLimit.isAccepted(BigDecimal.valueOf(-2)));
        assertFalse(ReviewRoundLimit.isAccepted(new BigDecimal("2.5")));
        assertFalse(ReviewRoundLimit.isAccepted(new BigDecimal("1e12")));
    }

    private static ReviewRoundLimit over(AppSettingRepository settings) {
        ReviewRoundLimit limit = new ReviewRoundLimit();
        limit.settings = settings;
        return limit;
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
