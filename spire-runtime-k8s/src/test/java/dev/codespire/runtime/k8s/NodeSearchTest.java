package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How long a unit waits for room before it moves, with the start timeout of an installation. Nothing sleeps. */
class NodeSearchTest {

    private final NodeSearch search = new NodeSearch(Duration.ofSeconds(300));

    /** The seconds without a node after which this wait gives up, or -1 for never. */
    private static long secondsOf(FullNodeWait wait) {
        Pod full = new PodBuilder().withNewSpec().endSpec()
                .withStatus(MovingUnit.refusal("Unschedulable", MovingUnit.FULL)).build();
        long now = System.nanoTime();
        for (long second = 0; second <= 1_000; second++) {
            if (wait.over(full, now + Duration.ofSeconds(second).toNanos()).isPresent()) {
                return second;
            }
        }
        return -1;
    }

    private static long endIn(long seconds) {
        return System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
    }

    @Test
    void aUnitMovesAfterAMinuteWithoutRoom() {
        search.at(MovingUnit.NODE_A);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(600))));
    }

    /** The new pair could not start in what is left, and its own failure would hide why the unit has no node. */
    @Test
    void aUnitDoesNotMoveWhenTheTimeIsNearlyOver() {
        search.at(MovingUnit.NODE_A);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(130))));
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(110))));
    }

    /** Room can come free on every node, also on one that was left, so the last pair may go to all of them. */
    @Test
    void afterTheLastMoveThePairGoesBackToAnyNodeAndStays() {
        for (String node : List.of(MovingUnit.NODE_A, MovingUnit.NODE_B)) {
            search.at(node);
            assertTrue(search.leave());
        }
        search.at("test-node-c");
        assertEquals(60, secondsOf(search.roomBesideIt(endIn(600))));

        assertFalse(search.leave());

        assertEquals(List.of(), search.full());
        search.at(MovingUnit.NODE_A);
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(600))));
    }

    @Test
    void aNodeThatIsNotKnownCannotBeLeft() {
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(600))));
    }

    /** A proxy pod that may go to every node waits, as it always did. */
    @Test
    void onlyAProxyPodThatMayNotGoEverywhereIsTakenAway() {
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(600))));
        search.at(MovingUnit.NODE_A);
        assertTrue(search.leave());

        assertEquals(20, secondsOf(search.roomForTheProxy(endIn(600))));
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(70))), "the way back needs time too");
        assertEquals(List.of(MovingUnit.NODE_A), search.full());
    }
}
