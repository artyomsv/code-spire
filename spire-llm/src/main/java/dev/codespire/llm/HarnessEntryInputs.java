package dev.codespire.llm;

import dev.codespire.contract.llm.AgentPathspec;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.PullRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The input files of one harness agent run (review agents, increment 3, Decision 3). Every entry gets the context and
 * every rule file; the lead gets the combined group's repository agents and, on a re-review, the prior findings to
 * judge; a separate built-in gets no agent file; a separate repository agent only its own; a separate entry on a
 * re-review gets the findings already reported, never to judge. Pure.
 */
public final class HarnessEntryInputs {

    /** Why an entry the plan does not hold is refused. */
    public static final String NOT_PLANNED = "not in this review's plan";

    private HarnessEntryInputs() {
    }

    /** What every entry of one review is built from: the pull request, the capped context and the plan. */
    public record Review(PullRequest pr, List<ContextItem> context, AgentPlan plan) {
    }

    /**
     * One entry's files and what its finish needs.
     *
     * @param entry     the entry, with a separate repository agent's {@code paths} filled
     * @param rules     the entry's rule files, blocking names and the lead's combined agents
     * @param capAgents the repository agents the entry's findings are capped as (AgentSeverityCap)
     * @param judgeOnly true for a lead with no combined group: it judges prior findings and reports none
     * @param notes     the summary's lines on this entry alone
     */
    public record Built(HarnessReviewInputs inputs, HarnessAgentEntry entry, HarnessRuleInputs.Rules rules,
                        Map<String, Boolean> capAgents, boolean judgeOnly, List<String> notes) {

        public Built {
            capAgents = Map.copyOf(capAgents);
            notes = List.copyOf(notes);
        }
    }

    /**
     * The files of {@code entry}. {@code priorOrNull} is the earlier review on a re-review (numbered for the lead, as
     * reported for a separate agent), null on a first review.
     *
     * @throws IllegalArgumentException with {@link #NOT_PLANNED} for an entry the plan does not hold
     */
    public static Built of(Review review, HarnessAgentEntry entry, HarnessReviewInputFiles.Prior priorOrNull) {
        ReviewRunBinding.Kind kind = priorOrNull == null ? ReviewRunBinding.Kind.REVIEW
                : ReviewRunBinding.Kind.RECONCILE;
        if (entry.leadEntry() ? !review.plan().hasLead(kind) : !review.plan().separate().contains(entry.agent())) {
            throw new IllegalArgumentException(NOT_PLANNED);
        }
        return entry.leadEntry() ? lead(review, entry, priorOrNull) : separate(review, entry, priorOrNull);
    }

    private static Built lead(Review review, HarnessAgentEntry entry, HarnessReviewInputFiles.Prior prior) {
        HarnessRuleInputs.Rules rules = HarnessRuleInputs.forEntry(review.context(),
                Set.copyOf(review.plan().combinedRepoAgents()));
        List<HarnessReviewInputs.InputFile> files = new ArrayList<>();
        files.add(HarnessReviewInputFiles.contextFile(review.pr(), review.context()));
        if (prior != null) {
            files.add(HarnessReviewInputFiles.priorFindingsFile(prior));
        }
        files.addAll(rules.files());
        return new Built(new HarnessReviewInputs(files), entry, rules, rules.agents(), !review.plan().hasCombined(),
                List.of());
    }

    private static Built separate(Review review, HarnessAgentEntry entry, HarnessReviewInputFiles.Prior prior) {
        RepoAgent agent = repositoryAgent(review.context(), entry.agent());
        HarnessRuleInputs.Rules rules = HarnessRuleInputs.forEntry(review.context(),
                agent == null ? Set.of() : Set.of(agent.name()));
        List<HarnessReviewInputs.InputFile> files = new ArrayList<>();
        files.add(HarnessReviewInputFiles.contextFile(review.pr(), review.context()));
        if (prior != null) {
            files.add(HarnessReviewInputFiles.reportedFindingsFile(prior.numbered()));
        }
        files.addAll(rules.files());
        if (agent == null) {
            return new Built(new HarnessReviewInputs(files), entry, rules, Map.of(), false, List.of());
        }
        // The cap is set from the agent's own header, not from what fitted the budget: a separate repository agent's
        // findings are always capped as its own (spec §1, "in a separate run the cap is strict").
        return new Built(new HarnessReviewInputs(files), entry.withPaths(agent.paths()), rules,
                Map.of(agent.name(), agent.blocking()), false, pathNotes(agent));
    }

    /** The note when the agent's globs cannot be passed to git, so its run reviews the whole change (Decision 4). */
    private static List<String> pathNotes(RepoAgent agent) {
        if (AgentPathspec.of(agent.paths()).isPresent()) {
            return List.of();
        }
        return List.of("Agent `" + agent.name() + "` reviewed the whole change: its paths cannot be passed to git as "
                + "they are.");
    }

    /** The valid repository agent of that name, or null for a built-in. */
    private static RepoAgent repositoryAgent(List<ContextItem> context, String name) {
        for (ContextItem item : context) {
            if (ContextItem.AGENT.equals(item.kind())) {
                RepoAgent agent = RepoAgent.parse(item.title(), item.body());
                if (agent.malformed() == null && agent.name().equals(name)) {
                    return agent;
                }
            }
        }
        return null;
    }
}
