package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.llm.AgentPlan;
import dev.codespire.llm.AgentReviewPrompt;
import dev.codespire.llm.DiffBudget;
import dev.codespire.llm.ReviewPromptBuilder;

import java.util.List;

/**
 * The prompt of one agent lane call (review agents, increment 2): the combined group's, or a separate agent's built
 * with the plan's separate agents of its own slice, so each worker, building only its own command, sizes the shared
 * diff beside the same longest tail and the agents of one slice send the same system and first user message, while a
 * slice with no room for its diff fails only its own agents (review of PR #502).
 */
final class AgentCallPrompt {

    private AgentCallPrompt() {
    }

    /**
     * What the prompt is built from: the review input, the recomputed plan, the model's input limits and the round's
     * locked text (round-aware re-review, slice 2; empty for none).
     */
    record Basis(ReviewPromptBuilder.ReviewInput input, AgentPlan plan, DiffBudget.Limits limits, String roundText) {

        /** Without a round text: today's prompt. */
        Basis(ReviewPromptBuilder.ReviewInput input, AgentPlan plan, DiffBudget.Limits limits) {
            this(input, plan, limits, "");
        }
    }

    /**
     * The round's delta for one agent call (round-aware re-review, slice 2). A separate agent limited to some paths
     * whose files did not change since the last reviewed head reads its whole slice, as today, rather than an empty
     * diff, and its call is paid. The merge's scope bound ({@link NewFindingScope}) then keeps a new Minor only on a
     * changed line, a Major or above anywhere before the round threshold, and a Blocker anywhere from it.
     */
    static ReviewDelta forAgent(GenerateAgentReview command, ReviewDelta delta, List<dev.codespire.contract.scm.FilePatch>
            whole, List<ContextItem> context) {
        if (command.agent() == null) {
            return delta;
        }
        AgentReviewPrompt.Reviewer reviewer = reviewer(command.agent(), context);
        RepoAgent agent = reviewer.repoAgent();
        boolean limited = agent != null && !agent.paths().isEmpty();
        if (!limited || !dev.codespire.llm.AgentDiffSlice.of(delta.patches(), agent).isEmpty()) {
            return delta;
        }
        boolean majorBlocks = command.reviewRound() != null && command.reviewRound().majorBlocks();
        return new ReviewDelta(whole, dev.codespire.contract.llm.RoundPrompts.text(null, majorBlocks));
    }

    /** On a re-review: the prior findings, placed by the reconcile's verdicts, which the agent must not report again. */
    static List<PriorFinding> exclusions(GenerateAgentReview command) {
        if (command.priorRun() == null) {
            return List.of();
        }
        List<PriorFinding> open = command.priorRun().findings().isEmpty() ? List.of()
                : ReconcileCall.exclusionsFrom(command.verdicts(), command.priorRun().findings());
        return dev.codespire.llm.DecidedFindings.withReported(open, command.priorRun().decided());
    }

    static ReviewPromptBuilder.Built of(GenerateAgentReview command, Basis basis) {
        ReviewPromptBuilder.Setup setup = new ReviewPromptBuilder.Setup(
                ReviewPromptBuilder.review(command.reviewPrompt(), command.lensAdditions())
                        .withRoundText(basis.roundText()), basis.limits());
        if (command.agent() == null) {
            return ReviewPromptBuilder.buildCombined(basis.input(), basis.plan(), setup);
        }
        List<String> separate = basis.plan().separate();
        List<AgentReviewPrompt.Reviewer> plan = separate.stream().map(name -> reviewer(name, basis.input().context())).toList();
        // Only this agent's slice is built (review of PR #502): another slice with no room for its diff stays its own.
        return AgentReviewPrompt.buildFor(basis.input(),
                new AgentReviewPrompt.Among(plan, plan.get(separate.indexOf(command.agent()))), setup);
    }

    /** A built-in agent by name, or the repository agent of that name in the capped context the plan was made from. */
    static AgentReviewPrompt.Reviewer reviewer(String agent, List<ContextItem> context) {
        if (AgentPlan.BUILT_IN_ORDER.contains(agent)) {
            return AgentReviewPrompt.Reviewer.builtIn(agent);
        }
        for (ContextItem item : context) {
            if (ContextItem.AGENT.equals(item.kind())) {
                RepoAgent parsed = RepoAgent.parse(item.title(), item.body());
                if (parsed.malformed() == null && agent.equals(parsed.name())) {
                    return AgentReviewPrompt.Reviewer.repository(parsed);
                }
            }
        }
        throw new IllegalStateException("The plan holds agent " + agent + " but the context has no such agent");
    }
}
