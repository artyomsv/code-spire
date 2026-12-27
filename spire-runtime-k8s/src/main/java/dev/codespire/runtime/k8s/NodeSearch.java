package dev.codespire.runtime.k8s;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The search of one create for a node that has room for the whole unit. The scheduler places the small proxy pod first
 * and does not know that a larger pod must follow it, so the first node can be too full although another is not.
 *
 * <p>Each move leaves out the nodes that were full. The search ends when no other node takes the proxy pod, or when the
 * last move found a full node too. The pair then goes back to any node and stays, because room can still come free when
 * another run ends, on a node that was left as well.
 */
final class NodeSearch {

    /** The moves to another node; the way back to any node comes after them. */
    static final int MAX_MOVES = 2;

    /** The scheduler answers at once, so a short wait is enough to know that no other node takes the proxy pod. */
    static final Duration NO_OTHER_NODE = Duration.ofSeconds(20);

    /** A wait for a node is at most this part of the start timeout, or a short start timeout would leave no time to move. */
    private static final int PART_OF_THE_START = 5;

    private final Duration unitStartTimeout;
    private final List<String> full = new ArrayList<>();
    /** The node of the present proxy pod, once it is known. */
    private String node;
    private boolean ended;

    NodeSearch(Duration unitStartTimeout) {
        this.unitStartTimeout = unitStartTimeout;
    }

    /** The nodes that had no room. */
    List<String> full() {
        return List.copyOf(full);
    }

    void at(String nodeOfTheProxyPod) {
        node = nodeOfTheProxyPod;
    }

    /**
     * For the proxy pod: only one that may not go to every node is taken away again.
     *
     * @param end when the wait for that pod ends
     */
    FullNodeWait roomForTheProxy(long end) {
        return full.isEmpty() ? FullNodeWait.never() : FullNodeWait.of(shortened(NO_OTHER_NODE), lastMoment(end));
    }

    /**
     * For a pod that must follow the proxy pod.
     *
     * @param end when a pair that is made again now must have started. For the first web pod that is later than the end of
     *            its own wait, because a move begins the time of the agent.
     */
    FullNodeWait roomBesideIt(long end) {
        boolean mayMove = !ended && node != null;
        return mayMove ? FullNodeWait.of(shortened(FullNodeWait.LIMIT), lastMoment(end)) : FullNodeWait.never();
    }

    /**
     * A pair that is made too late cannot start before its end, and would hide the scheduler's answer behind a failure of
     * its own. So as much time as a wait for room takes must be left for it.
     */
    private long lastMoment(long end) {
        return end - shortened(FullNodeWait.LIMIT).toNanos();
    }

    /** @return whether the pair goes to another node; false when it goes back to any node, and stays */
    boolean leave() {
        if (node == null || full.size() == MAX_MOVES) {
            full.clear();
            node = null;
            ended = true;
            return false;
        }
        full.add(node);
        node = null;
        return true;
    }

    private Duration shortened(Duration limit) {
        Duration part = unitStartTimeout.dividedBy(PART_OF_THE_START);
        return part.compareTo(limit) < 0 ? part : limit;
    }
}
