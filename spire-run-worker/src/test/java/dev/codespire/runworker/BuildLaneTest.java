package dev.codespire.runworker;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildLaneTest {

    static BuildLane lane(String setting) {
        BuildLane lane = new BuildLane();
        lane.setting = setting;
        return lane;
    }

    @Test
    void onAndOffAreReadInAnyCase() {
        assertTrue(lane("on").isOn());
        assertTrue(lane(" On ").isOn());
        assertFalse(lane("off").isOn());
        assertFalse(lane("OFF").isOn());
    }

    /** The channel's own switch would read "true" and "no" too, and would take a typing error for off. */
    @Test
    void anyOtherValueRefusesStartupNamingTheVariable() {
        for (String value : List.of("", "true", "no", "TEST-bad")) {
            IllegalStateException refusal =
                    assertThrows(IllegalStateException.class, () -> lane(value).check(null), value);
            assertTrue(refusal.getMessage().contains("SPIRE_RUN_BUILD_LANE"), refusal.getMessage());
        }
    }
}
