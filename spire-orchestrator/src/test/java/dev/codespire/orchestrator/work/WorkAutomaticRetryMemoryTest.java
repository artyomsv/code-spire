package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What the watch remembers must not grow with every item that ever waited (artyomsv/code-spire#754). */
class WorkAutomaticRetryMemoryTest {
    private static final WorkBaseMove.Move MOVE = new WorkBaseMove.Move("TEST-merged", "TEST-tip", "TEST-head");

    private Instant now = Instant.EPOCH;

    @Test void anEndedItemIsForgottenAfterADay() {
        WorkAutomaticRetryMemory memory = new WorkAutomaticRetryMemory();
        memory.clock = new WorkClock() {
            @Override public Instant now() { return now; }
        };
        memory.touched("TEST-ended", MOVE, false);
        now = now.plus(WorkAutomaticRetryMemory.MOVES_KEPT).minusSeconds(1);
        memory.touched("TEST-second", MOVE, true);
        assertEquals(2, memory.movesKept());
        assertEquals(Optional.of(false), memory.touched("TEST-ended", MOVE));
        now = now.plusSeconds(1);
        memory.touched("TEST-third", MOVE, true);
        assertEquals(2, memory.movesKept());
        assertEquals(Optional.empty(), memory.touched("TEST-ended", MOVE));
    }
}
