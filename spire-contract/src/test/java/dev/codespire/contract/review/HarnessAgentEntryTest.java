package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3: one harness agent run's entry. */
class HarnessAgentEntryTest {

    @Test
    void nullPathsAreEmpty() {
        assertEquals(List.of(), new HarnessAgentEntry("migrations", 1, null).paths());
    }

    @Test
    void leadHasNoAgent() {
        HarnessAgentEntry lead = HarnessAgentEntry.lead(1);

        assertTrue(lead.leadEntry());
        assertEquals("(combined call)", lead.label());
        assertFalse(HarnessAgentEntry.of("tests", 1).leadEntry());
        assertEquals("tests", HarnessAgentEntry.of("tests", 1).label());
    }

    @Test
    void refusesANegativeAttempt() {
        assertThrows(IllegalArgumentException.class, () -> HarnessAgentEntry.of("tests", -1));
    }

    @Test
    void withPathsKeepsTheAgentAndAttempt() {
        assertEquals(new HarnessAgentEntry("db", 2, List.of("db/**")),
                HarnessAgentEntry.of("db", 2).withPaths(List.of("db/**")));
    }
}
