package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * The search of one create for a node that has room for the whole unit. The scheduler places the small proxy pod first
 * and does not know that a larger pod must follow it, so the first node can be too full although another is not.
 *
 * <p>Where each pair may go is decided by {@link NodeRule}. This class adds the time: how long a refusal lasts before it
 * counts, and what is left for a new pair.
 */
final class NodeSearch {

    /** The scheduler answers at once, so a short wait is enough to know that no node of its rule takes the proxy pod. */
    static final Duration NO_OTHER_NODE = Duration.ofSeconds(20);

    /** A wait for a node is at most this part of the start timeout, or a short start timeout would leave no time to move. */
    private static final int PART_OF_THE_START = 5;

    private final Duration unitStartTimeout;
    private NodeRule rule = NodeRule.FIRST;
    /** The node of the present proxy pod, once it is known. */
    private String node;
    /** The present web pod's wait, once it began. */
    private FullNodeWait web;

    NodeSearch(Duration unitStartTimeout) {
        this.unitStartTimeout = unitStartTimeout;
    }

    /** {@code proxy}, with the rule for the node it may go to now. */
    Pod placed(Pod proxy) {
        return rule.on(proxy);
    }

    void at(String nodeOfTheProxyPod) {
        node = nodeOfTheProxyPod;
    }

    /** The node of the present proxy pod, or null when it has none. */
    String node() {
        return node;
    }

    /** For the proxy pod: one that may go to every node waits, as it always did. */
    FullNodeWait roomForTheProxy(LongSupplier end) {
        return rule.isFree() ? FullNodeWait.never() : room(shortened(NO_OTHER_NODE), end);
    }

    /**
     * For a pod that must follow the proxy pod.
     *
     * @param end when a pair that is made again now must have started. For the first web pod that is later than the end of
     *            its own wait, because a move begins the time of the agent.
     */
    FullNodeWait roomBesideIt(LongSupplier end) {
        return room(shortened(FullNodeWait.LIMIT), end);
    }

    /** {@link #roomBesideIt} for the web pod: one wait for each pair, however often it is asked for. */
    FullNodeWait roomForTheWebPod(LongSupplier end) {
        if (web == null) {
            web = roomBesideIt(end);
        }
        return web;
    }

    /** A pair made in the last moments cannot start, and would hide the scheduler's answer behind a failure of its own. */
    private static FullNodeWait room(Duration limit, LongSupplier end) {
        return FullNodeWait.of(limit, () -> end.getAsLong() - limit.toNanos());
    }

    /**
     * Whether nothing is gained by making the pods again.
     *
     * @param diskNode the node of the unit's disk, or null when it has none
     */
    boolean staysHere(String diskNode, long end) {
        return rule.keeps(refusal(diskNode, end));
    }

    /** The present pair is gone. A removal can be slow, so the time is read again, and not taken from before it. */
    NodeRule.Way leave(String diskNode, long end) {
        NodeRule.Refusal refusal = refusal(diskNode, end);
        NodeRule.Way way = rule.way(refusal);
        rule = rule.after(refusal);
        node = null;
        web = null;
        return way;
    }

    /** To leave out a node takes the time to see that no other one takes the proxy pod, and then to go back and start. */
    private NodeRule.Refusal refusal(String diskNode, long end) {
        Duration search = shortened(NO_OTHER_NODE).plus(shortened(FullNodeWait.LIMIT));
        return new NodeRule.Refusal(node, diskNode, end - System.nanoTime() >= search.toNanos());
    }

    private Duration shortened(Duration limit) {
        Duration part = unitStartTimeout.dividedBy(PART_OF_THE_START);
        return part.compareTo(limit) < 0 ? part : limit;
    }
}
