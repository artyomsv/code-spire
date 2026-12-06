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
import dev.codespire.diff.TokenBudget;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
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

    /** The key of the agents that read the whole diff with the whole context. */
    private static final Object WHOLE_DIFF = new Object();

    /**
     * What every agent with one slice sends alike: the user message rendered once, with the diff selected beside the
     * longest tail among them, so a short lens and a long one send byte-identical prefixes (review of PR #501).
     */
    private record Shared(String user, DiffSelection selection, Set<String> clipped, PromptSize size,
                          RuleSelection rules, List<ContextItem> context) {
    }

    /** One agent's prompt; for agents that run together, use {@link #buildAll} so they share one prefix. */
    public static ReviewPromptBuilder.Built build(ReviewPromptBuilder.ReviewInput input, Reviewer reviewer,
                                                  ReviewPromptBuilder.Setup setup) {
        return buildAll(input, List.of(reviewer), setup).getFirst();
    }

    /**
     * The prompts of a review's separate agents, in the order given. Agents that read the same slice share one user
     * message, its diff selected once with room for the longest of their tails, so every one of them fits and their
     * system and first user message are the same bytes.
     */
    public static List<ReviewPromptBuilder.Built> buildAll(ReviewPromptBuilder.ReviewInput input,
                                                           List<Reviewer> reviewers, ReviewPromptBuilder.Setup setup) {
        Map<Object, List<Reviewer>> bySlice = new LinkedHashMap<>();
        for (Reviewer reviewer : reviewers) {
            bySlice.computeIfAbsent(sliceKey(input, reviewer), key -> new ArrayList<>()).add(reviewer);
        }
        Map<Reviewer, ReviewPromptBuilder.Built> built = new HashMap<>();
        for (List<Reviewer> group : bySlice.values()) {
            Shared shared = shared(input, group, setup);
            group.forEach(reviewer -> built.put(reviewer, prompt(shared, reviewer, setup.review())));
        }
        return reviewers.stream().map(built::get).toList();
    }

    /** One agent among a plan's separate agents: {@code target} is one of {@code plan}. */
    public record Among(List<Reviewer> plan, Reviewer target) {
    }

    /**
     * One separate agent's prompt, built with the agents of its own slice only (review of PR #502): the longest tail
     * among them still sizes their shared diff, so they send one prefix, while a slice of other agents that has no room
     * for its diff ({@link DiffBudget.NoRoomForDiff}) fails only those agents.
     */
    public static ReviewPromptBuilder.Built buildFor(ReviewPromptBuilder.ReviewInput input, Among among,
                                                    ReviewPromptBuilder.Setup setup) {
        Object slice = sliceKey(input, among.target());
        List<Reviewer> group = among.plan().stream().filter(reviewer -> sliceKey(input, reviewer).equals(slice)).toList();
        return buildAll(input, group, setup).get(group.indexOf(among.target()));
    }

    /** Agents with the same key read the same patches and the same rules. */
    private static Object sliceKey(ReviewPromptBuilder.ReviewInput input, Reviewer reviewer) {
        return reviewer.slices() ? AgentDiffSlice.of(input.patches(), reviewer.repoAgent()) : WHOLE_DIFF;
    }

    private static Shared shared(ReviewPromptBuilder.ReviewInput input, List<Reviewer> group,
                                 ReviewPromptBuilder.Setup setup) {
        Reviewer first = group.getFirst();
        List<FilePatch> slice = AgentDiffSlice.of(input.patches(), first.repoAgent());
        List<ContextItem> context = first.slices()
                ? AgentDiffSlice.rulesFor(input.context(), AgentDiffSlice.paths(slice)) : input.context();
        TemplateWithAdditions review = setup.review();
        Map<String, String> values = ReviewPromptBuilder.backgroundValues(
                new ReviewPromptBuilder.ReviewInput(input.pr(), slice, context, input.alreadyReported()));
        Map<String, Integer> background = InputBudgets.forWindow(PromptKind.REVIEW, setup.limits());
        RuleSelection rules = RuleSelection.byFile(context,
                InputBudgets.budgetFor(PromptKind.REVIEW, ReviewResult.RULES_INPUT, background));
        values.put(ReviewResult.RULES_INPUT, rules.text());
        int budget = DiffBudget.forAgent(review, values, longestTail(group, review.additions()), setup.limits());
        DiffSelection selection = DiffSelection.byFile(slice, budget);
        values.put(DiffBudget.DIFF, selection.text());
        PromptRenderer.Rendered rendered = PromptRenderer.render(review, values,
                InputBudgets.withDiff(background, budget));
        return new Shared(rendered.prompt().user(), selection,
                ReviewPromptBuilder.clippedInputs(rendered, selection, rules),
                DiffBudget.sizeOf(selection.text(), budget, PromptKind.REVIEW), rules, context);
    }

    /** The longest of the group's tails, in estimated tokens: the diff budget leaves room for it. */
    private static String longestTail(List<Reviewer> group, LensAdditions additions) {
        return group.stream().map(reviewer -> reviewer.tail(additions))
                .max(Comparator.comparingInt(TokenBudget::estimateTokens)).orElse("");
    }

    private static ReviewPromptBuilder.Built prompt(Shared shared, Reviewer reviewer, TemplateWithAdditions review) {
        Prompt prompt = new Prompt(review.agentSystem(), shared.user(), reviewer.tail(review.additions()));
        return new ReviewPromptBuilder.Built(prompt, shared.selection().omittedFiles(), shared.clipped(),
                shared.size(), new ReviewPromptBuilder.Rules(shared.rules().notes(),
                        RuleSelection.blockingAmong(shared.context(), shared.rules().delivered()), reviewer.blocking()),
                ReviewPromptBuilder.inputNotes(shared.context()));
    }
}
