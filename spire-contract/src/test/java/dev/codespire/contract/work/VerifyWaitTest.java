package dev.codespire.contract.work;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class VerifyWaitTest {

    private static final long LIMIT = 60;

    @Test
    void itIsOverAfterTheLimitAndTheGrace() {
        Instant end = Instant.EPOCH.plusSeconds(LIMIT).plus(VerifyWait.GRACE);

        assertFalse(VerifyWait.isOver(Instant.EPOCH, LIMIT, end.minusMillis(1)));
        assertTrue(VerifyWait.isOver(Instant.EPOCH, LIMIT, end));
    }
}
