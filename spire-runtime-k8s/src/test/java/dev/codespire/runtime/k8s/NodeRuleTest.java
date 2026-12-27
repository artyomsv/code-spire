package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Every state of a unit that looks for a node, and what comes after each. The table is the one of RUN-TOPOLOGY.md 6B.3. */
class NodeRuleTest {

    private static final List<String> NODES = List.of("A", "B", "C", "D");

    /** The new pairs of one create, after the first: named in RUN-TOPOLOGY.md 6B.3. */
    private static final int MAX_NEW_PAIRS = 8;

    /** Far more than any search may need. */
    private static final int ENDLESS = 50;

    /** The states a test names, as "moves follows full only", with - for nothing. */
    private static NodeRule rule(String state) {
        String[] parts = state.split(" ");
        List<String> full = "-".equals(parts[2]) ? List.of() : Arrays.asList(parts[2].split("/"));
        return new NodeRule(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), full, orNull(parts[3]));
    }

    private static String orNull(String value) {
        return "-".equals(value) ? null : value;
    }

    /** {@code proxyAt} is - when the proxy pod itself is refused, and {@code disk} is - when the claim names no node. */
    @ParameterizedTest(name = "[{0}] proxy pod at {1}, disk {2}, time to search {3}: {4}")
    @CsvSource({
        // The first pair, free
        "0 0 - -,   A, -, true,  ANOTHER_NODE",
        "0 0 - -,   A, -, false, STAYS",
        "0 0 - -,   A, A, true,  STAYS",
        "0 0 - -,   A, B, true,  THE_NODE_OF_THE_DISK",
        "0 0 - -,   A, B, false, THE_NODE_OF_THE_DISK",
        // It left out one node
        "1 0 A -,   B, -, true,  ANOTHER_NODE",
        "1 0 A -,   B, -, false, ANY_NODE",
        "1 0 A -,   B, B, true,  STAYS",
        "1 0 A -,   B, A, true,  THE_NODE_OF_THE_DISK",
        "1 0 A -,   -, -, true,  ANY_NODE",
        "1 0 A -,   -, -, false, ANY_NODE",
        "1 0 A -,   -, A, true,  THE_NODE_OF_THE_DISK",
        // It left out two nodes
        "2 0 A/B -, C, -, true,  ANY_NODE",
        "2 0 A/B -, C, C, true,  STAYS",
        "2 0 A/B -, C, A, true,  THE_NODE_OF_THE_DISK",
        "2 0 A/B -, -, -, true,  ANY_NODE",
        "2 2 A/B -, C, A, true,  ANY_NODE",
        "2 2 A/B -, -, A, true,  ANY_NODE",
        // It must be where the disk is
        "1 1 A A,   A, A, true,  STAYS",
        "1 1 A A,   -, A, true,  STAYS",
        "1 1 A A,   A, -, true,  ANOTHER_NODE",
        "1 1 A A,   A, -, false, ANY_NODE",
        "1 1 A A,   -, -, true,  ANY_NODE",
        "1 1 A A,   A, B, true,  THE_NODE_OF_THE_DISK",
        "1 1 A A,   -, B, true,  THE_NODE_OF_THE_DISK",
        "2 2 - A,   A, A, true,  STAYS",
        "2 2 - A,   A, -, true,  ANY_NODE",
        "2 2 - A,   -, -, true,  ANY_NODE",
        "2 2 - A,   A, B, true,  ANY_NODE",
        "2 2 - A,   -, B, true,  ANY_NODE",
        // It went back, free again
        "1 0 - -,   A, -, true,  ANOTHER_NODE",
        "1 0 - -,   A, -, false, STAYS",
        "2 0 - -,   A, -, true,  STAYS",
        "2 0 - -,   A, A, true,  STAYS",
        "2 0 - -,   A, B, true,  THE_NODE_OF_THE_DISK",
        "2 2 - -,   A, -, true,  STAYS",
        "2 2 - -,   A, B, true,  STAYS",
    })
    void whatComesAfterARefusal(String state, String proxyAt, String disk, boolean hasTime, String expected) {
        NodeRule rule = rule(state);
        NodeRule.Refusal refusal = new NodeRule.Refusal(orNull(proxyAt), orNull(disk), hasTime);

        assertEquals(expected, rule.keeps(refusal) ? "STAYS" : rule.way(refusal).name());
    }

    /** B was only the wrong node, so it is not left out when the disk loses its node. */
    @Test
    void aNodeThatWasLeftForTheDiskIsNotAFullOne() {
        NodeRule atTheDisk = rule("1 0 A -").after(new NodeRule.Refusal("B", "A", true));
        assertEquals(rule("1 1 A A"), atTheDisk);

        assertEquals(rule("2 1 A -"), atTheDisk.after(new NodeRule.Refusal("A", null, true)));
    }

    @Test
    void theWayBackLeavesOutNoNodeAndKeepsTheMovesThatAreLeft() {
        assertEquals(rule("1 1 - -"), rule("1 1 A A").after(new NodeRule.Refusal(null, null, true)));
        assertEquals(rule("1 0 - -"), rule("1 0 A -").after(new NodeRule.Refusal("B", null, false)));
    }

    /** The time ran out during the removal, or the disk lost its node then. */
    @Test
    void aFreePairThatIsMadeAgainWithoutARuleCountsToo() {
        assertEquals(rule("2 1 - -"), rule("0 0 - -").after(new NodeRule.Refusal("A", null, false)));
        assertEquals(rule("2 1 - -"), rule("2 0 - -").after(new NodeRule.Refusal("A", null, true)));
    }

    /** Whatever the scheduler, the disk and the clock do: it ends, and at the number that the documents name. */
    @Test
    void everySearchEndsAfterEightNewPairs() {
        assertEquals(MAX_NEW_PAIRS, longestFrom(NodeRule.FIRST, new HashMap<>(), 0));
    }

    /** The most pairs that can still follow. It looks at every state on its way ({@link #check}). */
    private static int longestFrom(NodeRule rule, Map<NodeRule, Integer> known, int depth) {
        assertTrue(depth < ENDLESS, "the search does not end: " + rule);
        Integer before = known.get(rule);
        if (before != null) {
            return before;
        }
        int longest = 0;
        for (NodeRule.Refusal refusal : refusalsOf(rule)) {
            for (NodeRule next : check(rule, refusal)) {
                longest = Math.max(longest, 1 + longestFrom(next, known, depth + 1));
            }
        }
        known.put(rule, longest);
        return longest;
    }

    /** All that the scheduler can refuse under this rule, with all that the claim can say. */
    private static List<NodeRule.Refusal> refusalsOf(NodeRule rule) {
        List<String> places = new ArrayList<>(rule.only() == null ? NODES : List.of(rule.only()));
        places.removeIf(node -> rule.only() == null && rule.full().contains(node));
        if (!rule.isFree()) {
            places.add(null);
        }
        List<NodeRule.Refusal> all = new ArrayList<>();
        for (String place : places) {
            for (String disk : claims()) {
                all.add(new NodeRule.Refusal(place, disk, true));
                all.add(new NodeRule.Refusal(place, disk, false));
            }
        }
        return all;
    }

    private static List<String> claims() {
        List<String> claims = new ArrayList<>(NODES);
        claims.add(null);
        return claims;
    }

    /**
     * No rule may outlive its use: a pair stays under one only where its disk is, and a new pair gets one only for the disk
     * or with time to go back.
     *
     * @return the next rules. The time can run out during the removal, and the claim can change.
     */
    private static List<NodeRule> check(NodeRule rule, NodeRule.Refusal refusal) {
        String place = refusal.node() == null ? rule.only() : refusal.node();
        if (rule.keeps(refusal)) {
            assertTrue(rule.isFree() || refusal.diskNode() != null && refusal.diskNode().equals(place),
                    rule + " is kept for nothing after " + refusal);
            return List.of();
        }
        List<NodeRule> next = new ArrayList<>();
        for (String disk : claims()) {
            next.add(checkedNext(rule, new NodeRule.Refusal(refusal.node(), disk, false)));
            if (refusal.hasTimeToSearch()) {
                next.add(checkedNext(rule, new NodeRule.Refusal(refusal.node(), disk, true)));
            }
        }
        return next;
    }

    private static NodeRule checkedNext(NodeRule rule, NodeRule.Refusal afterTheRemoval) {
        NodeRule next = rule.after(afterTheRemoval);
        boolean isAtItsDisk = next.only() != null && next.only().equals(afterTheRemoval.diskNode());
        boolean canGoBack = next.only() == null && afterTheRemoval.hasTimeToSearch();
        assertTrue(next.isFree() || isAtItsDisk || canGoBack, next + " can start nowhere after " + afterTheRemoval);
        return next;
    }
}
