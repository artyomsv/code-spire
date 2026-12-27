package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import java.util.List;
import java.util.stream.Stream;

/**
 * Where the present pair of pods may go, and what comes after it when the scheduler keeps refusing one of its pods. Pure:
 * it reads no clock and no cluster, so a test walks through every state.
 *
 * <p>A pair that is free may go to every node. The other two rules hold only while they can help. A rule that can not is
 * dropped at the next refusal, and the pair is made again without one. The two counts make this end.
 *
 * @param moves   the pairs so far that had to leave out one more node
 * @param follows the pairs so far that had to go to the disk's node
 * @param full    the nodes that had no room for the unit
 * @param only    the one node this pair may go to, because the unit's disk is there; null without that rule
 */
record NodeRule(int moves, int follows, List<String> full, String only) {

    /** How often a unit leaves out one more node, and how often it follows its disk. */
    static final int MAX_MOVES = 2;

    /** The first pair. */
    static final NodeRule FIRST = new NodeRule(0, 0, List.of(), null);

    /** Where the next pair goes. */
    enum Way { ANOTHER_NODE, THE_NODE_OF_THE_DISK, ANY_NODE }

    /**
     * A pod that was refused for the whole limit.
     *
     * @param node            where the proxy pod is; null when that pod itself is refused
     * @param diskNode        what the claim says now; null when no node is chosen
     * @param hasTimeToSearch whether a pair that leaves out a node could still find none, go back and start
     */
    record Refusal(String node, String diskNode, boolean hasTimeToSearch) {
    }

    /**
     * Whether the pair stays where it is: its unit can start nowhere else, or a new pair would have the same rule. A pair
     * that is free stays also when it is not with its disk and has followed it often enough.
     */
    boolean keeps(Refusal refusal) {
        String place = refusal.node() == null ? only : refusal.node();
        boolean isWithItsDisk = refusal.diskNode() != null && refusal.diskNode().equals(place);
        return isWithItsDisk || (isFree() && way(refusal) == Way.ANY_NODE);
    }

    Way way(Refusal refusal) {
        if (refusal.diskNode() != null) {
            return follows < MAX_MOVES ? Way.THE_NODE_OF_THE_DISK : Way.ANY_NODE;
        }
        boolean canLeaveOutItsNode = refusal.node() != null && moves < MAX_MOVES && refusal.hasTimeToSearch();
        return canLeaveOutItsNode ? Way.ANOTHER_NODE : Way.ANY_NODE;
    }

    /** The rule of the next pair, once the present one is gone. */
    NodeRule after(Refusal refusal) {
        return switch (way(refusal)) {
            // The node that is left was only the wrong one, so it is not remembered as full.
            case THE_NODE_OF_THE_DISK -> new NodeRule(moves, follows + 1, full, refusal.diskNode());
            case ANOTHER_NODE -> new NodeRule(moves + 1, follows,
                    Stream.concat(full.stream(), Stream.of(refusal.node())).distinct().toList(), null);
            // Without a rule there is nothing to drop: the time or the disk's node went away during the removal. That counts
            // too, or a free pair could be made again for ever.
            case ANY_NODE -> isFree() ? new NodeRule(MAX_MOVES, follows + 1, List.of(), null)
                    : new NodeRule(moves, follows, List.of(), null);
        };
    }

    boolean isFree() {
        return only == null && full.isEmpty();
    }

    /** {@code proxy}, bound to this rule. */
    Pod on(Pod proxy) {
        return only == null ? NodePlacement.awayFrom(proxy, full) : NodePlacement.onlyOn(proxy, only);
    }
}
