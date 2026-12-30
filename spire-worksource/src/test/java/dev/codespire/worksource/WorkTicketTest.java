package dev.codespire.worksource;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkTicketTest {
    private final Instant changed = Instant.EPOCH;
    private final Instant started = changed.plusSeconds(5);
    private final Set<String> labels = Set.of("TEST-label");

    @Test
    void oldConstructorsCannotInferStateFromDisplayText() {
        assertEquals(WorkTicket.State.UNKNOWN, new WorkTicket(null, "", "", "closed", labels).state());
        assertEquals(WorkTicket.State.UNKNOWN, new WorkTicket(null, "", "", "open", labels, changed).state());
        assertEquals(WorkTicket.State.UNKNOWN, new WorkTicket(null, "", "", "Done", labels, changed, started).state());
    }

    @ParameterizedTest
    @EnumSource(WorkTicket.State.class)
    void startingAReadPreservesAllTrackerEvidence(WorkTicket.State state) {
        WorkTicket ticket = new WorkTicket(null, "title", "body", "display", labels, changed, null, state);
        assertEquals(new WorkTicket(null, "title", "body", "display", labels, changed, started, state),
                ticket.startedAt(started));
    }
}
