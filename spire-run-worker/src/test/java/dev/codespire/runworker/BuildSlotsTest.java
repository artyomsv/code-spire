package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class BuildSlotsTest {

    private static BuildSlots slots(String setting, String buildLane) {
        BuildSlots slots = new BuildSlots();
        slots.hand = new WorkInHand();
        slots.setting = setting;
        slots.reviewSlots = 3;
        slots.buildLane = BuildLaneTest.lane(buildLane);
        return slots;
    }

    @Test
    void aWholeNumberOfAtLeastOneIsTaken() {
        assertEquals(1, BuildSlots.slotsOf("1"));
        assertEquals(4, BuildSlots.slotsOf(" 4 "));
    }

    @Test
    void anythingElseRefusesStartupNamingTheVariable() {
        for (String value : List.of("0", "-1", "two", "", "1.5")) {
            IllegalStateException refusal =
                    assertThrows(IllegalStateException.class, () -> slots(value, "on").check(null), value);
            assertTrue(refusal.getMessage().contains("SPIRE_RUN_BUILD_CONCURRENCY"), refusal.getMessage());
        }
    }

    @Test
    void theStartNamesTheSlotsOfBothLanes() {
        assertEquals("run slots of this worker: 3 for reviews (SPIRE_RUN_REVIEW_CONCURRENCY), 2 for factory runs"
                + " (SPIRE_RUN_BUILD_CONCURRENCY)", slots("2", "on").announcement());
    }

    @Test
    void theSlotsOfAWorkerWithoutTheBuildLaneAreNotOffered() {
        assertEquals(2, slots("2", "on").offered());
        assertEquals(0, slots("2", "off").offered());
    }

    @Test
    void theSlotsOfAWorkerThatDrainsAreNotOffered() {
        BuildSlots slots = slots("2", "on");

        slots.hand.drain();

        assertEquals(0, slots.offered());
    }

    @Test
    void aWorkerWithoutTheBuildLaneSaysThatItHasNoSlotForIt() {
        assertTrue(slots("2", "off").announcement().endsWith("none for factory runs (SPIRE_RUN_BUILD_LANE is off)"));
    }
}
