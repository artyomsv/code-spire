package dev.codespire.worksource;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class TrackerTimeTest {
    @ParameterizedTest
    @ValueSource(strings = {"2026-09-13T12:00:00Z", "2026-09-13T12:00:00.000Z", "2026-09-13T14:00:00.000+02:00",
            "2026-09-13T14:00:00.000+0200", "2026-09-13T07:00:00.000-0500"})
    void readsTheFormOfEachTracker(String value) {
        assertEquals(Instant.parse("2026-09-13T12:00:00Z"), TrackerTime.parse(value));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "TEST-no time", "2026-09-13"})
    void aMissingOrUnreadableTimeIsNone(String value) {
        assertNull(TrackerTime.parse(value));
    }

    @Test
    void aTicketGivesItsTitleWithTheTimeOfItsLastChange() {
        Instant changed = Instant.parse("2026-09-13T12:00:00Z");
        WorkTicket ticket = new WorkTicket(null, "TEST-title", "TEST-body", "open", java.util.Set.of(), changed);
        assertEquals(new TicketTitle("TEST-title", changed), ticket.observedTitle());
        Instant start = Instant.parse("1970-01-01T00:00:01Z");
        assertEquals(new TicketTitle("TEST-title", changed, java.util.Set.of("TEST-label"), start),
                ticket.startedAt(start).observedTitle().labelled(java.util.Set.of("TEST-label")));
    }
}
