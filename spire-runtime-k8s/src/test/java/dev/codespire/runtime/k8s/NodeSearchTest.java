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

    private static final String NODE_C = "test-node-c";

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

    private void leave(String node) {
        search.at(node);
        assertEquals(NodeSearch.Way.ANOTHER_NODE, search.leave(null));
    }

    @Test
    void aUnitMovesAfterAMinuteWithoutRoom() {
        search.at(MovingUnit.NODE_A);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(600))));
    }

    /** 60 s to start, and before them the 20 s that show that no other node takes the proxy pod. */
    @Test
    void aUnitDoesNotLeaveOutANodeWhenThereIsNoTimeToGoBack() {
        search.at(MovingUnit.NODE_A);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(150))));
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(130))));
    }

    /** With a start timeout of 50 s both times are a fifth of it: 10 s without room, and 10 + 10 s for the move. */
    @Test
    void aShortStartTimeoutShortensBothTimes() {
        NodeSearch fast = new NodeSearch(Duration.ofSeconds(50));
        fast.at(MovingUnit.NODE_A);

        assertEquals(10, secondsOf(fast.roomBesideIt(endIn(35))));
        assertEquals(-1, secondsOf(fast.roomBesideIt(endIn(25))));
    }

    /** That pair leaves out no node, so it needs no time to find out that no other one takes it. */
    @Test
    void aUnitThatUsedItsMovesNeedsOnlyTheTimeOfAStart() {
        leave(MovingUnit.NODE_A);
        leave(MovingUnit.NODE_B);
        search.at(NODE_C);

        assertEquals(60, secondsOf(search.roomBesideIt(endIn(130))));
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(110))));
    }

    /** Room can come free on every node, also on one that was left, so the last pair may go to all of them. */
    @Test
    void afterTheLastMoveThePairGoesBackToAnyNodeAndStays() {
        leave(MovingUnit.NODE_A);
        leave(MovingUnit.NODE_B);
        search.at(NODE_C);
        assertTrue(search.mayLeaveAFullNode());

        assertEquals(NodeSearch.Way.ANY_NODE, search.leave(null));

        assertEquals(List.of(), leftOut());
        assertFalse(search.mayLeaveAFullNode());
    }

    @Test
    void aNodeThatIsNotKnownCannotBeLeft() {
        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(600))));
    }

    /** A proxy pod that may go to every node waits, as it always did. */
    @Test
    void onlyAProxyPodThatMayNotGoEverywhereIsTakenAway() {
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(600))));
        leave(MovingUnit.NODE_A);

        assertEquals(20, secondsOf(search.roomForTheProxy(endIn(600))));
        assertEquals(List.of(MovingUnit.NODE_A), leftOut());
    }

    /** The removal of the old pods takes a part of the 80 s that a move needs, and the way back must still be open. */
    @Test
    void aProxyPodThatNoNodeTakesMayGoBackLate() {
        leave(MovingUnit.NODE_A);

        assertEquals(20, secondsOf(search.roomForTheProxy(endIn(50))));
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(30))), "nothing starts in the last seconds");
    }

    /** The unit pod can be deleted by somebody else. The new pair must not leave out a node, because it cannot go back. */
    @Test
    void aPairThatIsMadeAgainAfterTheWayBackMayStillGoToAnyNode() {
        leave(MovingUnit.NODE_A);
        assertEquals(NodeSearch.Way.ANY_NODE, search.leave(null));
        search.at(MovingUnit.NODE_B);

        assertEquals(NodeSearch.Way.ANY_NODE, search.leave(null));

        assertEquals(List.of(), leftOut());
    }

    /** Its unit could start nowhere else. */
    @Test
    void aProxyPodThatMustBeWhereTheDiskIsWaitsThere() {
        search.at(MovingUnit.NODE_B);

        assertEquals(NodeSearch.Way.THE_NODE_OF_THE_DISK, search.leave(MovingUnit.NODE_A));

        assertEquals(MovingUnit.NODE_A, MovingUnit.onlyNode(search.placed(PodFixtures.proxyPod())));
        assertEquals(-1, secondsOf(search.roomForTheProxy(endIn(600))));
    }

    /** Each pair on the disk's node is a move, so a disk that changes its node again and again moves nothing for ever. */
    @Test
    void afterTheLastMoveThePairStaysAtTheNodeOfTheDisk() {
        leave(MovingUnit.NODE_A);
        search.at(MovingUnit.NODE_B);
        search.leave(MovingUnit.NODE_A);
        search.at(MovingUnit.NODE_A);

        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(600))));
    }

    /** The scheduler can write the disk's node after the pair went back, and that pair could then never start. */
    @Test
    void aPairThatWentBackMayStillFollowItsDiskOnce() {
        search.leave(null);
        search.at(MovingUnit.NODE_B);
        assertEquals(60, secondsOf(search.roomBesideIt(endIn(600))));

        search.leave(MovingUnit.NODE_A);
        search.at(MovingUnit.NODE_A);

        assertEquals(-1, secondsOf(search.roomBesideIt(endIn(600))));
    }
}
