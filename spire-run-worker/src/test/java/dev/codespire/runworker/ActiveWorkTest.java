package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ActiveWorkTest {

    private static final String RUN = "TEST-run";

    private final ActiveWork<String> active = new ActiveWork<>();

    @Test
    void oneThreadThatLeavesDoesNotTakeAwayTheMarkOfAnother() {
        active.enter(RUN);
        active.enter(RUN);

        active.leave(RUN);
        assertTrue(active.contains(RUN));

        active.leave(RUN);
        assertFalse(active.contains(RUN));
    }

    @Test
    void nobodyEntersAloneBesideAnother() {
        assertTrue(active.enterAlone(RUN));
        assertFalse(active.enterAlone(RUN));

        active.enter(RUN);
        active.leave(RUN);
        assertTrue(active.contains(RUN), "who entered alone is still there");
    }
}
