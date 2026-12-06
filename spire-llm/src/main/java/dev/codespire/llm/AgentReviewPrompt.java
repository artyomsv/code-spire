package dev.codespire.llm;

import dev.codespire.contract.llm.AgentModePrompts;
import dev.codespire.contract.llm.AgentPrompts;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.TemplateWithAdditions;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.FilePatch;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A separate review agent's prompt (review agents, increment 2, Decision 4): the system message is the agent-mode one
 * and the user message today's REVIEW body over the agent's slice, both the same for every agent with the same slice,
 * so a provider's cache can serve them; the agent's own text is the prompt's tail, sent last. Untrusted data never
 * enters the system message, and the data's fence sentinels are neutralized, so it cannot pose as the tail. Pure.
 */
public final class AgentReviewPrompt {

    private AgentReviewPrompt() {
    }

    /**
     * Which agent the prompt is for.
     *
     * @param name      a built-in agent's name, or the repository agent's
     * @param repoAgent the repository agent, or null for a built-in agent
     */
    public record Reviewer(String name, RepoAgent repoAgent) {

        /** A built-in agent: one of {@link AgentPrompts#BUILT_IN_ORDER}. */
        public static Reviewer builtIn(String name) {
            AgentPrompts.lensKind(name);
            return new Reviewer(name, null);
        }

        /** A repository agent the worker already read and validated. */
        public static Reviewer repository(RepoAgent agent) {
            return new Reviewer(agent.name(), agent);
        }

        /** The last message: a built-in's lens with the operator's addition, or the agent's lead and instructions. */
        String tail(LensAdditions additions) {
            if (repoAgent == null) {
                PromptKind lens = AgentPrompts.lensKind(name);
                return AgentModePrompts.agentTail(name, PromptCatalog.lensWithAddition(lens, additions.of(lens)));
            }
            return AgentModePrompts.agentTail(name, AgentPrompts.section(name, repoAgent.body()));
        }

        /** For the agent severity cap: a repository agent and whether it is blocking; a built-in has no cap entry. */
        Map<String, Boolean> blocking() {
            return repoAgent == null ? Map.of() : Map.of(name, repoAgent.blocking());
        }

        /** True when the agent reads only part of the diff. */
        boolean slices() {
            return repoAgent != null && !repoAgent.paths().isEmpty();
        }
    }

    /** The agent's prompt over its slice of the diff and the rules that apply to it. */
    public static ReviewPromptBuilder.Built build(ReviewPromptBuilder.ReviewInput input, Reviewer reviewer,
                                                  ReviewPromptBuilder.Setup setup) {
        List<FilePatch> slice = AgentDiffSlice.of(input.patches(), reviewer.repoAgent());
        List<ContextItem> context = reviewer.slices()
                ? AgentDiffSlice.rulesFor(input.context(), AgentDiffSlice.paths(slice)) : input.context();
        ReviewPromptBuilder.ReviewInput sliced =
                new ReviewPromptBuilder.ReviewInput(input.pr(), slice, context, input.alreadyReported());
        TemplateWithAdditions review = setup.review();
        String tail = reviewer.tail(review.additions());
        Map<String, String> values = ReviewPromptBuilder.backgroundValues(sliced);
        Map<String, Integer> background = InputBudgets.forWindow(PromptKind.REVIEW, setup.limits());
        RuleSelection rules = RuleSelection.byFile(context,
                InputBudgets.budgetFor(PromptKind.REVIEW, ReviewResult.RULES_INPUT, background));
        values.put(ReviewResult.RULES_INPUT, rules.text());
        int budget = DiffBudget.forAgent(review, values, tail, setup.limits());
        DiffSelection selection = DiffSelection.byFile(slice, budget);
        values.put(DiffBudget.DIFF, selection.text());
        PromptRenderer.Rendered rendered = PromptRenderer.render(review, values,
                InputBudgets.withDiff(background, budget));
        Set<String> clipped = ReviewPromptBuilder.clippedInputs(rendered, selection, rules);
        Prompt prompt = new Prompt(review.agentSystem(), rendered.prompt().user() + tail, tail);
        return new ReviewPromptBuilder.Built(prompt, selection.omittedFiles(), clipped,
                DiffBudget.sizeOf(selection.text(), budget, PromptKind.REVIEW),
                new ReviewPromptBuilder.Rules(rules.notes(),
                        RuleSelection.blockingAmong(context, rules.delivered()), reviewer.blocking()),
                ReviewPromptBuilder.inputNotes(context));
    }
}
