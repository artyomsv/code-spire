package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Max repository agents per review, applied once to the context (review agents increment 2, Decision 1). */
class AgentCapTest {

    private static final ContextItem RULE = new ContextItem(ContextItem.RULE, ".codespire", "- TEST rule", null);

    private static ContextItem agent(String name) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md",
                "---\nkind: agent\nname: " + name + "\n---\nTEST check " + name + ".", null);
    }

    private static List<ContextItem> agents(String... names) {
        List<ContextItem> items = new ArrayList<>();
        items.add(RULE);
        for (String name : names) {
            items.add(agent(name));
        }
        return items;
    }

    private static List<String> kept(List<ContextItem> capped) {
        return capped.stream().filter(i -> ContextItem.AGENT.equals(i.kind())).map(ContextItem::title).toList();
    }

    private static List<String> noted(List<ContextItem> capped) {
        return capped.stream().filter(i -> ContextItem.RULE_NOT_DELIVERED.equals(i.kind()))
                .map(i -> i.title() + ": " + i.body()).toList();
    }

    @Test
    void keepsTheFirstNInNameOrder() {
        List<ContextItem> capped = AgentCap.apply(agents("a", "b", "c", "d", "e", "f"), 4);

        assertEquals(List.of(".codespire.d/a.md", ".codespire.d/b.md", ".codespire.d/c.md", ".codespire.d/d.md"),
                kept(capped));
        assertEquals(List.of(
                ".codespire.d/e.md: not run: at most 4 repository agents run in one review",
                ".codespire.d/f.md: not run: at most 4 repository agents run in one review"), noted(capped));
        assertEquals(RULE, capped.getFirst(), "other items are untouched");
    }

    @Test
    void zeroDropsEveryAgent() {
        List<ContextItem> capped = AgentCap.apply(agents("a", "b"), 0);

        assertEquals(List.of(), kept(capped));
        assertEquals(2, noted(capped).size());
    }

    @Test
    void malformedAgentsDoNotTakeASlot() {
        ContextItem malformed = new ContextItem(ContextItem.AGENT, ".codespire.d/bad.md",
                "---\nkind: agent\nname: bad\nrun: both\n---\nTEST check.", null);
        List<ContextItem> context = List.of(malformed, agent("a"), agent("b"));

        List<ContextItem> capped = AgentCap.apply(context, 2);

        assertSame(context, capped, "nothing dropped: the malformed agent took no place");
    }

    @Test
    void nothingDroppedIsTheSameList() {
        List<ContextItem> context = agents("a", "b");

        assertSame(context, AgentCap.apply(context, 4));
        assertSame(context, AgentCap.apply(context, 2));
    }
}
