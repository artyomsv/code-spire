package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * The search of one create for a node that has room for the whole unit. The scheduler places the small proxy pod first
 * and does not know that a larger pod must follow it, so the first node can be too full although another is not.
 *
 * <p>Each move leaves out the nodes that were full. The search ends when no other node takes the proxy pod, or when the
 * last move found a full node too. The pair then goes back to any node and stays, because room can still come free when
 * another run ends, on a node that was left as well.
 *
 * <p>A disk that got a node binds the unit to it. When the pair is on another node, it goes to the disk's node, also after
 * the search has ended. A pair that went there after the last move stays there, so this ends too.
 */
final class NodeSearch {

    /** The moves to another node; the way back to any node, or a last one to the disk's node, can come after them. */
    static final int MAX_MOVES = 2;

    /** The scheduler answers at once, so a short wait is enough to know that no other node takes the proxy pod. */
    static final Duration NO_OTHER_NODE = Duration.ofSeconds(20);

    /** A wait for a node is at most this part of the start timeout, or a short start timeout would leave no time to move. */
    private static final int PART_OF_THE_START = 5;

    /** Where a pair goes that leaves its node. */
    enum Way { ANOTHER_NODE, THE_NODE_OF_THE_DISK, ANY_NODE }

    private final Duration unitStartTimeout;
    private final List<String> full = new ArrayList<>();
    private int moves;
    /** The node of the present proxy pod, once it is known. */
    private String node;
    /** The one node the present pair may go to, because the unit's disk is there; null for a pair without that rule. */
    private String nodeOfTheDisk;
    /** The present web pod's wait, once it began. */
    private FullNodeWait web;
    private boolean ended;

    NodeSearch(Duration unitStartTimeout) {
        this.unitStartTimeout = unitStartTimeout;
    }

    /** {@code proxy}, with the rule for the node it may go to now. */
    Pod placed(Pod proxy) {
        return nodeOfTheDisk == null ? NodePlacement.awayFrom(proxy, full) : NodePlacement.onlyOn(proxy, nodeOfTheDisk);
    }

    void at(String nodeOfTheProxyPod) {
        node = nodeOfTheProxyPod;
    }

    boolean isAt(String aNode) {
        return aNode.equals(node);
    }

    /** The node of the present proxy pod, or null when it has none. */
    String node() {
        return node;
    }

    /** Whether a full node is still a reason to leave. After the search has ended only the disk's node is one. */
    boolean mayLeaveAFullNode() {
        return !ended;
    }

    /**
     * For the proxy pod: only one that leaves out nodes is taken away again. One that must be where the disk is waits there.
     * It needs less time than another move: a pod that leaves out every usable node can never start, so going back late is
     * never worse than staying.
     *
     * @param end when the wait for that pod ends
     */
    FullNodeWait roomForTheProxy(LongSupplier end) {
        return full.isEmpty() || nodeOfTheDisk != null ? FullNodeWait.never()
                : room(shortened(NO_OTHER_NODE), end, shortened(NO_OTHER_NODE));
    }

    /**
     * For a pod that must follow the proxy pod.
     *
     * @param end when a pair that is made again now must have started. For the first web pod that is later than the end of
     *            its own wait, because a move begins the time of the agent.
     */
    FullNodeWait roomBesideIt(LongSupplier end) {
        boolean isAtItsLastNode = ended && nodeOfTheDisk != null;
        return node == null || isAtItsLastNode ? FullNodeWait.never()
                : room(shortened(FullNodeWait.LIMIT), end, timeOfAMove());
    }

    /** {@link #roomBesideIt} for the web pod: one wait for each pair, however often it is asked for. */
    FullNodeWait roomForTheWebPod(LongSupplier end) {
        if (web == null) {
            web = roomBesideIt(end);
        }
        return web;
    }

    /**
     * A pair that is made too late cannot start before its end, and would hide the scheduler's answer behind a failure of
     * its own. One that leaves out a node needs more: the time to see that no other node takes it, and then to go back.
     */
    private Duration timeOfAMove() {
        Duration start = shortened(FullNodeWait.LIMIT);
        boolean mayLeaveOutANode = !ended && moves < MAX_MOVES;
        return mayLeaveOutANode ? start.plus(shortened(NO_OTHER_NODE)) : start;
    }

    private static FullNodeWait room(Duration limit, LongSupplier end, Duration reserve) {
        return FullNodeWait.of(limit, () -> end.getAsLong() - reserve.toNanos());
    }

    /**
     * The present pair is gone.
     *
     * @param diskNode the node of the unit's disk, or null when it has none
     */
    Way leave(String diskNode) {
        boolean hadANode = node != null;
        if (hadANode && !full.contains(node)) {
            full.add(node);
        }
        node = null;
        web = null;
        nodeOfTheDisk = diskNode;
        if (diskNode != null) {
            moves++;
            ended = ended || moves >= MAX_MOVES;
            return Way.THE_NODE_OF_THE_DISK;
        }
        if (ended || !hadANode || moves >= MAX_MOVES) {
            full.clear();
            ended = true;
            return Way.ANY_NODE;
        }
        moves++;
        return Way.ANOTHER_NODE;
    }

    private Duration shortened(Duration limit) {
        Duration part = unitStartTimeout.dividedBy(PART_OF_THE_START);
        return part.compareTo(limit) < 0 ? part : limit;
    }
}
