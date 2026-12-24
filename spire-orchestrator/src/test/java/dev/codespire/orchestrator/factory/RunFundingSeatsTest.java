package dev.codespire.orchestrator.factory;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With no seat free, a run on a seat is refused with the time the first returns, and a key never pays in its place.
 * A plain unit test; the pool is a fake overriding every method {@link RunFunding#fund} reaches.
 */
class RunFundingSeatsTest {

    private static final Instant BACK = Instant.parse("2026-12-03T10:00:00Z");

    private final List<String> reached = new ArrayList<>();
    private final List<String> keyAsks = new ArrayList<>();

    private boolean healthUnreadable;

    private RunFunding funding(Instant returnsAt) {
        HarnessCredentialPool pool = new HarnessCredentialPool() {
            @Override
            public Optional<PoolMember> selectSubscription(String harness) {
                return Optional.empty();
            }

            @Override
            public Selection select(Optional<String> keyKind) {
                keyAsks.add("key");
                throw new AssertionError("a seat run never asks for a key");
            }
        };
        SeatRestStore seatRests = new SeatRestStore() {
            @Override
            public PoolHealth seatHealth(String harness) {
                if (healthUnreadable) throw new IllegalStateException("The seats of " + harness + " could not be read");
                return new PoolHealth(1, 0, returnsAt == null ? 0 : 1, returnsAt, 0, null, 0);
            }
        };
        return RunFundingFixtures.funding(reached, pool, seatRests);
    }

    private static RunFunding.Choice seatChoice() {
        return new RunFunding.Choice("codex", "TEST-model", null, true);
    }

    @Test
    void restingSeatsRefuseWithTheTime() {
        SeatsRestingException refused = assertThrows(SeatsRestingException.class,
                () -> funding(BACK).fund(seatChoice(), "TEST-work"));

        assertEquals("subscription_resting", refused.getMessage());
        assertEquals(BACK, refused.returnsAt());
        assertTrue(refused.runRefusal().contains(SeatSentences.utc(BACK)));
    }

    @Test
    void aRestingSeatNeverFallsBackToAKey() {
        assertThrows(SeatsRestingException.class, () -> funding(BACK).fund(seatChoice(), "TEST-work"));

        assertEquals(List.of(), keyAsks);
    }

    @Test
    void anUnreadableSeatHealthRefusesAsUnavailableAndAsksForNoKey() {
        healthUnreadable = true;

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> funding(null).fund(seatChoice(), "TEST-work"));

        assertEquals("subscription_unavailable", refused.getMessage());
        assertEquals(List.of(), keyAsks);
    }

    @Test
    void noRestingSeatStaysUnavailable() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> funding(null).fund(seatChoice(), "TEST-work"));

        assertEquals("subscription_unavailable", refused.getMessage());
        assertEquals(IllegalStateException.class, refused.getClass());
    }
}
