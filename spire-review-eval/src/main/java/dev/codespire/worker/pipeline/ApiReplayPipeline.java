package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.llm.AgentPlan;
import dev.codespire.llm.FindingsParser;
import dev.codespire.llm.ReviewPromptBuilder;
import dev.codespire.worker.adapters.WorkerLlmProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * One first review of one head on the API path, made of the review worker's own steps in the order the product runs
 * them (review agents 2c, the API replay). It lives in the worker's package only to reach those package-private steps;
 * it adds no review logic of its own:
 *
 * <ul>
 *   <li>the plan: {@link AgentPlan#forApi}, as {@link LeadPlan} computes it;</li>
 *   <li>no fan-out: the prompt, call, caps, 7a rule and scope bound of {@code ReviewWorker.runReviewCall};</li>
 *   <li>a fan-out: each entry's prompt, call, tag and caps from {@link AgentReviewWorker}, called in parallel as the
 *   orchestrator dispatches them, then the merge, 7a rule and scope bound of {@link MergeWorker};</li>
 *   <li>then the 7c verify call of {@link VerifyWorker}, when asked for ({@link ReplayVerify}).</li>
 * </ul>
 *
 * <p>Every paid call is first admitted by the {@link Meter}, for the whole batch, so the spend cap stops a review
 * before any of its calls is sent.
 */
public final class ApiReplayPipeline {

    /** The review id the agent commands carry; nothing reads it back. */
    static final String REVIEW_ID = "review-eval-api";

    /** What paid calls go through: an admission before each batch and a provider that records each call's use. */
    public interface Meter {

        /** Allows the batch, or throws before any of its calls is sent. */
        void admit(List<Prompt> prompts, ModelParams params);

        /** The provider one call named {@code call} is sent through. */
        LlmProvider named(String call, LlmProvider provider);
    }

    /** The model client, the depth, and whether the 7c verify call runs. */
    public record Setup(WorkerLlmProvider.LlmClient client, ReviewDepth depth, boolean verify) {
    }

    /** One head: its pull request, its diff and its context (the target branch's rule and agent files). */
    public record Head(PullRequest pr, Diff diff, List<ContextItem> context) {
    }

    /** One fan-out entry: null for the combined group, else the agent's name, and its prompt or why it has none. */
    private record Entry(String agent, ReviewPromptBuilder.Built built, RuntimeException failure) {
    }

    private final Setup setup;
    private final Meter meter;

    public ApiReplayPipeline(Setup setup, Meter meter) {
        this.setup = setup;
        this.meter = meter;
    }

    /** The result the product would post for this head on a first review, before the verdict. */
    public ReviewResult review(Head head) {
        AgentPlan plan = AgentPlan.forApi(setup.depth(), head.context());
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(head.pr(), head.diff().files(),
                head.context(), List.of());
        ReviewResult result = plan.fansOut() ? fannedOut(input, plan) : single(input);
        return setup.verify() ? new ReplayVerify(setup.client(), meter).verified(result, head.diff()) : result;
    }

    /** The one review call: {@code ReviewWorker.runReviewCall} with no prior run and no reconcile. */
    private ReviewResult single(ReviewPromptBuilder.ReviewInput input) {
        WorkerLlmProvider.LlmClient client = setup.client();
        ReviewPromptBuilder.Built built = ReviewPromptBuilder.buildWithAdditions(input,
                ReviewPromptBuilder.review(null, LensAdditions.NONE), client.limits());
        meter.admit(List.of(built.prompt()), client.params());
        Completion completion = PaidCalls.complete(meter.named(label(null), client.provider()), client.params(),
                new PaidCalls.Call(built.prompt(), built.size()));
        ReviewResult parsed = ReviewClipping.apply(FindingsParser.parse(completion), built, null);
        return NewFindingScope.bound(parsed, new InterHeadDiff.NotBounded());
    }

    /** Every planned entry's call in parallel, then {@code MergeWorker.merge} on what answered. */
    private ReviewResult fannedOut(ReviewPromptBuilder.ReviewInput input, AgentPlan plan) {
        List<Entry> entries = entries(input, plan);
        List<Prompt> prompts = entries.stream().filter(e -> e.built() != null).map(e -> e.built().prompt()).toList();
        meter.admit(prompts, setup.client().params().withCacheSharedPrefix(true));
        List<FindingMerge.AgentAnswer> answers = new ArrayList<>();
        List<FailedAgent> failed = new ArrayList<>();
        collect(entries, answers, failed);
        if (answers.isEmpty()) {
            throw new IllegalStateException("No agent answered: " + failed);
        }
        ReviewResult merged = ReviewClipping.withReconcile(FindingMerge.merge(answers, failed), null);
        return NewFindingScope.bound(UnprovenFindings.dropped(merged), new InterHeadDiff.NotBounded());
    }

    /** The combined group first when it has an agent, then each separate agent, with its prompt built. */
    private List<Entry> entries(ReviewPromptBuilder.ReviewInput input, AgentPlan plan) {
        List<String> names = new ArrayList<>();
        if (plan.hasCombined()) {
            names.add(null);
        }
        names.addAll(plan.separate());
        List<Entry> entries = new ArrayList<>();
        for (String agent : names) {
            try {
                entries.add(new Entry(agent, AgentCallPrompt.of(command(agent), new AgentCallPrompt.Basis(input, plan,
                        setup.client().limits())), null));
            } catch (RuntimeException e) {
                // A slice with no room for its diff fails only its own agents (review of PR #502).
                entries.add(new Entry(agent, null, e));
            }
        }
        return entries;
    }

    /** Sends every entry with a prompt at once and waits for all; a failed call is a failed agent, as posted. */
    private void collect(List<Entry> entries, List<FindingMerge.AgentAnswer> answers, List<FailedAgent> failed) {
        List<Future<ReviewResult>> calls = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Entry entry : entries) {
                calls.add(entry.built() == null ? null : pool.submit(() -> answer(entry)));
            }
        }
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            ReviewResult answer = calls.get(i) == null ? null : outcome(calls.get(i));
            if (answer == null) {
                failed.add(new FailedAgent(entry.agent() == null ? FailedAgent.COMBINED : entry.agent(),
                        AgentReviewWorker.CALL_FAILED));
            } else {
                answers.add(new FindingMerge.AgentAnswer(entry.agent(), answer));
            }
        }
    }

    /** {@code AgentReviewWorker.call}: the paid call, then the tag and the caps; the shared prefix is cached. */
    private ReviewResult answer(Entry entry) {
        WorkerLlmProvider.LlmClient client = setup.client();
        ModelParams params = entry.agent() == null ? client.params() : client.params().withCacheSharedPrefix(true);
        Completion completion = PaidCalls.complete(meter.named(label(entry.agent()), client.provider()), params,
                new PaidCalls.Call(entry.built().prompt(), entry.built().size()));
        ReviewResult parsed = FindingsParser.parse(completion);
        return ReviewClipping.forAgent(entry.agent() == null ? parsed : ReviewClipping.tagged(parsed, entry.agent()),
                entry.built());
    }

    /** The call's answer, or null when it failed; the failure is printed, never its prompt. */
    private static ReviewResult outcome(Future<ReviewResult> call) {
        try {
            return call.get();
        } catch (ExecutionException e) {
            System.err.println("An agent call failed: " + e.getCause().getClass().getSimpleName() + ": "
                    + e.getCause().getMessage());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the agent calls", e);
        }
    }

    /** The agent command an orchestrator would send for this entry, as far as the prompt reads it. */
    private GenerateAgentReview command(String agent) {
        ReviewAgents agents = new ReviewAgents(1, setup.depth(), ReviewAgents.DEFAULT_MAX_REPO_AGENTS)
                .withSeparateRuns();
        return new GenerateAgentReview(REVIEW_ID, null, 0, null, 1, agent, 1, null, agents, null, List.of(), null,
                LensAdditions.NONE, null, null, null, false);
    }

    /** The call's name in the replay's record: {@code combined}, or {@code agent:<name>}. */
    static String label(String agent) {
        return agent == null ? "combined" : "agent:" + agent;
    }
}
