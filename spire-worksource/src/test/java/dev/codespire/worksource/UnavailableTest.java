package dev.codespire.worksource;

import dev.codespire.worksource.WorkSource.Fetch.Refusal;
import dev.codespire.worksource.WorkSource.Fetch.Unavailable;
import java.time.Instant;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UnavailableTest {
    @Test
    void earlierConstructorsCannotSupplyADirectTicketStatus() {
        assertEquals(Refusal.NONE, new Unavailable("TEST-404").refusal());
        assertEquals(Refusal.NONE, new Unavailable("TEST-410", Instant.EPOCH).refusal());
        Unavailable denied = new Unavailable("TEST-404", true, null);
        assertTrue(denied.accessLost());
        assertEquals(Refusal.ACCESS_DENIED, denied.refusal());
    }

    @Test
    void aRateLimitTakesPrecedenceOverARefusal() {
        Unavailable limited = Unavailable.fromTicketRead("TEST-limit", OptionalInt.of(410), Instant.EPOCH);
        assertEquals(Instant.EPOCH, limited.retryAt());
        assertFalse(limited.accessLost());
        assertEquals(Refusal.NONE, limited.refusal());
    }
}
