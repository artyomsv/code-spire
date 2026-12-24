package dev.codespire.orchestrator.work;

import dev.codespire.worksource.TicketTitle;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TitleReadOrderTest {
    private static final Instant EARLIER = Instant.parse("1970-01-01T00:00:01Z");
    private static final Instant LATER = Instant.parse("1970-01-01T00:00:02Z");

    @Test
    void aReadReplacesWhatAnEarlierOneGave() {
        assertTrue(TitleReadOrder.mayReplace(read(LATER, null), EARLIER, null));
        assertTrue(TitleReadOrder.mayReplace(read(LATER, null), null, null));
        assertFalse(TitleReadOrder.mayReplace(read(EARLIER, null), LATER, null));
    }

    /** A replica of the tracker can answer a later read with an older state. */
    @Test
    void anOlderStateOfTheTicketReplacesNothing() {
        assertTrue(TitleReadOrder.mayReplace(read(LATER, LATER), EARLIER, EARLIER));
        assertTrue(TitleReadOrder.mayReplace(read(LATER, EARLIER), EARLIER, EARLIER));
        assertFalse(TitleReadOrder.mayReplace(read(LATER, EARLIER), EARLIER, LATER));
        assertFalse(TitleReadOrder.mayReplace(read(LATER, null), EARLIER, EARLIER));
    }

    @Test
    void aReadWhoseStartIsNotKnownReplacesNothing() {
        assertFalse(TitleReadOrder.mayReplace(read(null, LATER), null, null));
    }

    private static TicketTitle read(Instant started, Instant changed) {
        return new TicketTitle("TEST-title", changed).startedAt(started);
    }
}
