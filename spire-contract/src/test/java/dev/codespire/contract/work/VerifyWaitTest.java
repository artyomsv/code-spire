package dev.codespire.contract.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class VerifyWaitTest {

    @Test
    void itIsTheLimitAndTheGrace() {
        assertEquals(Duration.ofMinutes(16), VerifyWait.of(60));
    }

    @Test
    void itIsOverAtItsEnd() {
        assertFalse(VerifyWait.isOver(Instant.EPOCH, Instant.EPOCH.minusMillis(1)));
        assertTrue(VerifyWait.isOver(Instant.EPOCH, Instant.EPOCH));
    }
}
