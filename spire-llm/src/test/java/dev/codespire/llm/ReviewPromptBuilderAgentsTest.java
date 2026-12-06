package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Repository agents in the API review prompt, and the no-agent prompt's recorded baseline (review agents, spec §1). */
class ReviewPromptBuilderAgentsTest {

    private static final PullRequest PR = ReviewPromptBuilderTest.PR;

    private static final String DIFF = ReviewPromptBuilderTest.DIFF;

    private static final ContextItem DB_AGENT = new ContextItem(ContextItem.AGENT, ".codespire.d/db.md",
            "---\nkind: agent\nname: db\nblocking: true\n---\nTEST-AGENT check the migrations.", null);

    /** A repository with agent files none of which run gets today's prompt, byte for byte (review agents, §1). */
    @Test
    void noSelectedAgentKeepsThePinnedPrompt() {
        ContextItem skipped = new ContextItem(ContextItem.RULE_NOT_DELIVERED, ".codespire.d/db.md",
                "not run: its paths match no changed file", null);

        ReviewPromptBuilder.Built with = ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of(skipped));
        ReviewPromptBuilder.Built without = ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of());

        assertEquals(without.prompt().system(), with.prompt().system());
        assertEquals(without.prompt().user(), with.prompt().user());
        assertTrue(with.agents().isEmpty());
    }

    /**
     * Pins the API review prompt with no repository agent to a recorded text (review of PR #500), so a change to the
     * no-agent path fails here rather than comparing the builder with itself.
     */
    @Test
    void theNoAgentPromptMatchesItsBaseline() throws java.io.IOException {
        java.nio.file.Path baseline = java.nio.file.Path.of("src", "test", "resources", "prompt-baselines",
                "api-review-no-agents.txt");
        ReviewPromptBuilder.Built built = ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of());
        String composed = built.prompt().system() + "\n=====USER=====\n" + built.prompt().user();

        assertEquals(java.nio.file.Files.readString(baseline, java.nio.charset.StandardCharsets.UTF_8)
                .replace("\r\n", "\n"), composed, "The no-agent API prompt changed. If on purpose, replace " + baseline
                + " with the composed text in this failure (the JUnit XML in the CI test-results artifact).");
    }

    /**
     * Max repository agents 0 runs no repository agent: the prompt is the no-agent prompt, byte for byte, and each
     * dropped agent is named (review agents increment 2, Review Focus 2).
     */
    @Test
    void zeroAgentsKeepsThePinnedPrompt() {
        ContextItem other = new ContextItem(ContextItem.AGENT, ".codespire.d/web.md",
                "---\nkind: agent\nname: web\n---\nTEST-AGENT check the pages.", null);
        List<ContextItem> capped = AgentCap.apply(List.of(DB_AGENT, other), 0);

        ReviewPromptBuilder.Built with = ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), capped);
        ReviewPromptBuilder.Built without = ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of());

        assertEquals(without.prompt().system(), with.prompt().system());
        assertEquals(without.prompt().user(), with.prompt().user());
        assertEquals(List.of(
                "`.codespire.d/db.md` was not run: at most 0 repository agents run in one review.",
                "`.codespire.d/web.md` was not run: at most 0 repository agents run in one review."),
                with.ruleNotes());
    }

    /** The combined call with every agent in it is today's prompt, byte for byte (review agents increment 2). */
    @Test
    void buildCombinedWithEveryAgentIsBuildWithAdditions() {
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(PR, UnifiedDiffParser.parse(DIFF),
                List.of(DB_AGENT), List.of());
        dev.codespire.contract.llm.TemplateWithAdditions review = ReviewPromptBuilder.review(null,
                new dev.codespire.contract.llm.LensAdditions("- TEST-s", "", "", ""));
        AgentPlan plan = AgentPlan.of(dev.codespire.contract.review.ReviewDepth.ECONOMY, false, input.context());

        ReviewPromptBuilder.Built combined = ReviewPromptBuilder.buildCombined(input, plan,
                new ReviewPromptBuilder.Setup(review, DiffBudget.Limits.UNKNOWN));
        ReviewPromptBuilder.Built today = ReviewPromptBuilder.buildWithAdditions(input, review,
                DiffBudget.Limits.UNKNOWN);

        assertEquals(today.prompt(), combined.prompt());
        assertEquals(today.ruleNotes(), combined.ruleNotes());
        assertEquals(today.agents(), combined.agents());
    }

    /** A Standard combined call keeps the built-ins and leaves out the agent that runs alone. */
    @Test
    void buildCombinedLeavesOutASeparateAgent() {
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(PR, UnifiedDiffParser.parse(DIFF),
                List.of(DB_AGENT), List.of());
        AgentPlan plan = AgentPlan.of(dev.codespire.contract.review.ReviewDepth.STANDARD, false, input.context());

        ReviewPromptBuilder.Built combined = ReviewPromptBuilder.buildCombined(input, plan,
                new ReviewPromptBuilder.Setup(ReviewPromptBuilder.review(null, null), DiffBudget.Limits.UNKNOWN));

        assertEquals(ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of()).prompt(),
                combined.prompt());
        assertTrue(combined.agents().isEmpty());
    }

    @Test
    void oneAgentIsInTheSystemMessage() {
        ReviewPromptBuilder.Built built =
                ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of(DB_AGENT));

        String system = built.prompt().system();
        assertTrue(system.contains(dev.codespire.contract.llm.AgentPrompts.lead("db")
                + "\nTEST-AGENT check the migrations."), system);
        assertTrue(system.contains("\"agent\":"), system);
        assertFalse(system.contains("kind: agent"), "the header is not instructions");
        assertEquals(java.util.Map.of("db", true), built.agents());
        assertTrue(built.ruleNotes().contains("Repository agents applied: `db`."), built.ruleNotes().toString());
    }

    @Test
    void agentTextNeverReachesTheLinkedContext() {
        ReviewPromptBuilder.Built built =
                ReviewPromptBuilder.build(PR, UnifiedDiffParser.parse(DIFF), List.of(DB_AGENT));

        assertFalse(built.prompt().user().contains("TEST-AGENT"), built.prompt().user());
    }
}
