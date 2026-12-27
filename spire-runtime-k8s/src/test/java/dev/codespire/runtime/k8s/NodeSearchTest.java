package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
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

    private static LongSupplier endIn(long seconds) {
        long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        return () -> end;
    }

    private List<String> leftOut() {
        return MovingUnit.avoided(search.placed(PodFixtures.proxyPod()));
    }

    private NodeRule.Way leaveWith(long seconds) {
        return search.leave(null, endIn(seconds).getAsLong());
    }

    private void leaveNodeA() {
        search.at(MovingUnit.NODE_A);
        assertEquals(NodeRule.Way.ANOTHER_NODE, leaveWith(600));
    }

    @Test
    void aUnitMovesAfterAMinuteWithoutRoom() {
        search.at(MovingUnit.NODE_A);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(600))));
    }

    /** The new pair could not start in what is left, and its own failure would hide why the unit has no node. */
    @Test
    void nothingMovesInTheLastMinute() {
        search.at(MovingUnit.NODE_A);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(130))));
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(110))));
    }

    /** 60 s to start, and before them the 20 s that show that no other node takes the proxy pod. */
    @Test
    void aUnitDoesNotLeaveOutANodeWhenThereIsNoTimeToGoBack() {
        search.at(MovingUnit.NODE_A);

        assertFalse(search.staysHere(null, endIn(90).getAsLong()));
        assertTrue(search.staysHere(null, endIn(70).getAsLong()));
    }

    /** The removal of the old pods used up what was left, so the new pair must not leave out a node. */
    @Test
    void aPairThatIsMadeLateGoesToAnyNodeAtOnce() {
        search.at(MovingUnit.NODE_A);

        assertEquals(NodeRule.Way.ANY_NODE, leaveWith(70));

        assertEquals(List.of(), leftOut());
        search.at(MovingUnit.NODE_A);
        assertTrue(search.staysHere(null, endIn(600).getAsLong()), "the search began again");
    }

    /** With a start timeout of 50 s each time is a fifth of it, 10 s. */
    @Test
    void aShortStartTimeoutShortensEveryTime() {
        NodeSearch fast = new NodeSearch(Duration.ofSeconds(50));
        fast.at(MovingUnit.NODE_A);

        assertEquals(10, secondsOf(fast.roomBesideIt(endIn(25))));
        assertEquals(-1, secondsOf(fast.roomBesideIt(endIn(15))));
        assertFalse(fast.staysHere(null, endIn(25).getAsLong()));
        assertTrue(fast.staysHere(null, endIn(15).getAsLong()));
    }

    /** A proxy pod that may go to every node waits, as it always did. */
    @Test
    void onlyAProxyPodThatMayNotGoEverywhereIsTakenAway() {
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(600))));
        leaveNodeA();

        assertEquals(20, secondsOf(search.roomForTheProxy(endIn(600))));
        assertEquals(List.of(MovingUnit.NODE_A), leftOut());
    }

    /** It can start nowhere, so going back late is never worse than staying. */
    @Test
    void aProxyPodThatNoNodeTakesMayGoBackLate() {
        leaveNodeA();

        assertEquals(20, secondsOf(search.roomForTheProxy(endIn(50))));
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(30))), "nothing starts in the last seconds");
    }

    /** The disk can lose its node, so a refusal there counts too, and the claim is then read again. */
    @Test
    void aPairAtTheNodeOfTheDiskIsStillWatched() {
        search.at(MovingUnit.NODE_B);
        long end = endIn(600).getAsLong();
        assertEquals(NodeRule.Way.THE_NODE_OF_THE_DISK, search.leave(MovingUnit.NODE_A, end));
        assertEquals(MovingUnit.NODE_A, MovingUnit.onlyNode(search.placed(PodFixtures.proxyPod())));

        assertEquals(20, secondsOf(search.roomForTheProxy(endIn(600))));
        assertTrue(search.staysHere(MovingUnit.NODE_A, end));
        assertFalse(search.staysHere(null, end));

        search.at(MovingUnit.NODE_A);
        assertEquals(60, secondsOf(search.roomBesideIt(endIn(600))));
        assertTrue(search.staysHere(MovingUnit.NODE_A, end));
        assertFalse(search.staysHere(null, end));
    }
}
