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
        assertEquals(denied, denied.withTicketStatus(OptionalInt.of(403)));
        Unavailable outage = new Unavailable("TEST-outage");
        assertEquals(outage, outage.withTicketStatus(OptionalInt.of(404)));
    }

    @Test
    void aRateLimitTakesPrecedenceOverARefusal() {
        Unavailable limited = new Unavailable("TEST-limit", true, Instant.EPOCH).withTicketStatus(OptionalInt.of(410));
        assertEquals(Instant.EPOCH, limited.retryAt());
        assertFalse(limited.accessLost());
        assertEquals(Refusal.NONE, limited.refusal());
    }
}
