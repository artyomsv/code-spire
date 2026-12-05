package dev.codespire.llm;

import dev.codespire.contract.llm.AgentPrompt;
import dev.codespire.contract.review.ContextItem;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The repository agents a review runs, read from its context (review agents, spec §1, increment 1). */
class AgentSelectionTest {

    private static ContextItem agent(String file, String header) {
        return new ContextItem(ContextItem.AGENT, file, "---\nkind: agent\n" + header + "---\nTEST check " + file, null);
    }

    @Test
    void readsNameBodyAndBlocking() {
        AgentSelection selection = AgentSelection.of(List.of(
                agent(".codespire.d/a.md", "name: a\nblocking: true\n"),
                agent(".codespire.d/b.md", "name: b\n"),
                new ContextItem(ContextItem.RULE, ".codespire", "TEST rule", null)));

        assertEquals(List.of(new AgentPrompt("a", "TEST check .codespire.d/a.md"),
                new AgentPrompt("b", "TEST check .codespire.d/b.md")), selection.prompts());
        assertEquals(Map.of("a", true, "b", false), selection.blocking());
        assertEquals(List.of("Repository agents applied: `a`, `b`."), selection.notes());
    }

    @Test
    void noAgentsIsNothing() {
        AgentSelection selection = AgentSelection.of(List.of(new ContextItem(ContextItem.RULE, ".codespire", "r", null)));

        assertTrue(selection.prompts().isEmpty());
        assertTrue(selection.blocking().isEmpty());
        assertTrue(selection.notes().isEmpty());
    }

    @Test
    void economyNotesARunOverride() {
        AgentSelection selection = AgentSelection.of(List.of(
                agent(".codespire.d/a.md", "name: a\nrun: separate\n"),
                agent(".codespire.d/b.md", "name: b\nmodel: cheap\n")));

        assertEquals(List.of("Repository agents applied: `a`, `b`.",
                "`.codespire.d/a.md` asks to run separately or on the cheap model; this repository reviews in Economy, "
                        + "so it ran in the combined call on the review model.",
                "`.codespire.d/b.md` asks to run separately or on the cheap model; this repository reviews in Economy, "
                        + "so it ran in the combined call on the review model."), selection.notes());
    }

    /** The worker only sends valid agents; one that does not parse here is left out, never run with defaults. */
    @Test
    void anUnreadableAgentIsLeftOut() {
        AgentSelection selection = AgentSelection.of(List.of(agent(".codespire.d/a.md", "name: A\n")));

        assertTrue(selection.prompts().isEmpty());
    }
}
