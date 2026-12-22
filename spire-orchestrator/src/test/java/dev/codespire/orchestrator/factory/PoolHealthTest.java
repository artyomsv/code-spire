package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which reason a pool with nothing to hand out gives when its members have several. */
class PoolHealthTest {

    private static final Instant EARLY = Instant.parse("2027-01-01T00:00:00Z");
    private static final Instant LATE = Instant.parse("2027-01-02T00:00:00Z");

    /** No key, every key switched off, or the provider switched off: none of them is a member. */
    @Test
    void noMemberIsEmpty() {
        assertEquals(new Selection.Empty(), new PoolHealth(0, 0, 0, null, 0, null, 0).whyNothingIsAvailable());
    }

    @Test
    void theMemberThatReturnsFirstNamesTheReason() {
        assertEquals(new Selection.OverBudget(EARLY),
                new PoolHealth(2, 0, 1, LATE, 1, EARLY, 0).whyNothingIsAvailable());
        assertEquals(new Selection.Resting(EARLY, 0),
                new PoolHealth(2, 0, 1, EARLY, 1, LATE, 0).whyNothingIsAvailable());
        assertEquals(new Selection.Resting(EARLY, 0),
                new PoolHealth(2, 0, 1, EARLY, 1, EARLY, 0).whyNothingIsAvailable());
    }

    /** A refused key never returns by itself, so it decides only when every key is refused. */
    @Test
    void aRefusedMemberDecidesOnlyWhenAllAreRefused() {
        assertEquals(new Selection.OverBudget(EARLY),
                new PoolHealth(2, 1, 0, null, 1, EARLY, 0).whyNothingIsAvailable());
        assertEquals(new Selection.Resting(EARLY, 1),
                new PoolHealth(2, 1, 1, EARLY, 0, null, 0).whyNothingIsAvailable());
        assertEquals(new Selection.AllRejected(2), new PoolHealth(2, 2, 0, null, 0, null, 0).whyNothingIsAvailable());
    }

    /** One check brings a waiting key back, so it is said before the refused ones, and after a key that returns alone. */
    @Test
    void aKeyThatWaitsForACheckIsNamedBeforeTheRefusedOnes() {
        assertEquals(new Selection.AddressChanged(1), new PoolHealth(1, 0, 0, null, 0, null, 1).whyNothingIsAvailable());
        assertEquals(new Selection.AddressChanged(1), new PoolHealth(2, 1, 0, null, 0, null, 1).whyNothingIsAvailable());
        assertEquals(new Selection.Resting(EARLY, 0),
                new PoolHealth(2, 0, 1, EARLY, 0, null, 1).whyNothingIsAvailable());
        assertEquals(new Selection.OverBudget(EARLY),
                new PoolHealth(2, 0, 0, null, 1, EARLY, 1).whyNothingIsAvailable());
    }

    @Test
    void aWaitingMemberCountsAsExhausted() {
        assertTrue(new PoolHealth(2, 1, 0, null, 0, null, 1).exhausted());
        assertFalse(new PoolHealth(3, 1, 0, null, 0, null, 1).exhausted());
    }

    @Test
    void aMemberOverItsBudgetCountsAsExhausted() {
        assertTrue(new PoolHealth(3, 1, 1, EARLY, 1, LATE, 0).exhausted());
        assertFalse(new PoolHealth(4, 1, 1, EARLY, 1, LATE, 0).exhausted());
    }
}
