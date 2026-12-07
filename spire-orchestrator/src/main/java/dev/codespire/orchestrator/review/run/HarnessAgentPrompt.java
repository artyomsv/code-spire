package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.AgentPrompts;
import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.llm.TemplateWithAdditions;
import dev.codespire.contract.review.HarnessReviewInputs;

import java.util.Set;

/**
 * The prompt of one harness agent run (review agents, increment 3, Decisions 4 and 10): a separate agent's run, which
 * applies one lens to the change or to its slice, and the judge-only lead of a re-review whose agents all run
 * separately. The lead with a combined group uses {@link HarnessReviewPrompt#compose} and
 * {@link HarnessReviewPrompt#composeReReview} with its built-in lenses limited ({@code TemplateWithAdditions
 * .withLenses}). Pure and static; the shared parts are {@link HarnessReviewPrompt}'s, so the runs read alike.
 */
public final class HarnessAgentPrompt {

    /** The diff command line of {@link HarnessReviewPrompt#PREAMBLE}, ending where a pathspec is appended. */
    private static final String DIFF_COMMAND_END = "HEAD) HEAD\n";

    /** Rule 3 of the preamble, as an agent with one lens reads it. */
    private static final String EVERY_LENS = "3. Apply every lens above to every changed hunk";

    private static final String ONE_LENS = "3. Apply your one lens to every changed hunk";

    private static final String JUDGE_ONLY_LENS = "3. Read the change to judge the prior findings below, not to look "
            + "for new ones";

    private static final String SLICE_LINE = "Report findings only on files this command lists; read any other file "
            + "you need.\n";

    /** A separate agent's rule on a re-review: the prior findings are listed only so as not to report them again. */
    private static final String REPORTED_RULE = """
            6. This pull request was reviewed before. /inputs/reported-findings.md lists the findings already \
            reported. Never report one of them again as a new finding, even if it is still present, moved or in a \
            renamed file.
            """;

    /** The judge-only lead's last rule: the review's agents report the new findings, each in its own run. */
    private static final String JUDGE_ONLY_RULE = """
            Report no new findings: leave findings empty. The review's agents report them, each in its own run.
            """;

    private HarnessAgentPrompt() {
    }

    /**
     * One separate agent's run.
     *
     * @param agent    the agent's name: a built-in or a repository agent
     * @param pathspec the agent's slice for the diff command ({@code AgentPathspec}), empty for the whole change
     * @param reReview true when the pull request was reviewed before, so the reported findings are named
     */
    public record AgentRun(String agent, String pathspec, boolean reReview) {

        public AgentRun {
            pathspec = pathspec == null ? "" : pathspec;
        }

        boolean builtIn() {
            return AgentPrompts.BUILT_IN_ORDER.contains(agent);
        }
    }

    /**
     * A separate agent's prompt: the REVIEW system text, only its own lens (a built-in's lens base, or a repository
     * agent's input file), the preamble with its slice, the line that names it, the self-check, the agent variant of the
     * locked suffix and the last line. Never a verdict request: only the lead judges prior findings.
     */
    public static String composeAgent(TemplateWithAdditions review, HarnessReviewPrompt.ReviewTarget target,
                                      AgentRun run) {
        String lens = run.builtIn() ? AgentPrompts.reviewLenses(review.additions(), Set.of(run.agent())) + "\n\n" : "";
        return review.template().system() + "\n\n" + lens + preamble(target, run)
                + "You are the " + run.agent() + " reviewer. Set \"agent\": \"" + run.agent()
                + "\" on every finding.\n" + (run.reReview() ? REPORTED_RULE : "") + HarnessReviewPrompt.SELF_CHECK
                + HarnessReviewPrompt.ANSWER_SHAPE + AgentPrompts.reviewSuffix() + "\n\n"
                + HarnessReviewPrompt.SELF_CHECK_ADDENDUM + "\n\n" + HarnessReviewPrompt.CONTRACT_MAPPING + "\n\n"
                + HarnessReviewPrompt.LAST_LINE + "\n";
    }

    /**
     * The lead of a re-review whose agents all run separately: the RECONCILE system text, the preamble, the prior
     * findings' rules and a verdict per prior finding, and no new findings.
     */
    public static String composeJudgeOnly(PromptTemplate reconcile, HarnessReviewPrompt.ReviewTarget target) {
        String preamble = basePreamble(target).replace(EVERY_LENS, JUDGE_ONLY_LENS);
        return reconcile.system() + "\n\n" + preamble + HarnessReviewPrompt.RE_REVIEW_RULES + JUDGE_ONLY_RULE
                + HarnessReviewPrompt.ANSWER_SHAPE + PromptCatalog.lockedSystemSuffix(PromptKind.REVIEW) + "\n\n"
                + HarnessReviewPrompt.VERDICTS_ADDENDUM + "\n\n" + HarnessReviewPrompt.CONTRACT_MAPPING + "\n\n"
                + HarnessReviewPrompt.LAST_LINE + "\n";
    }

    /** The preamble with the agent's slice on the diff command, one lens in rule 3, and its own file for a repo agent. */
    private static String preamble(HarnessReviewPrompt.ReviewTarget target, AgentRun run) {
        String preamble = basePreamble(target).replace(EVERY_LENS, ONE_LENS);
        if (!run.pathspec().isEmpty()) {
            preamble = preamble.replace(DIFF_COMMAND_END, "HEAD) HEAD" + run.pathspec() + "\n" + SLICE_LINE);
        }
        if (run.builtIn()) {
            return preamble;
        }
        int rule2 = preamble.indexOf("2. Read every changed hunk");
        return preamble.substring(0, rule2) + agentRule(target, run.agent()) + preamble.substring(rule2);
    }

    /** A repository agent's rule 1a: its one input file is its only lens, under the locked lead. */
    private static String agentRule(HarnessReviewPrompt.ReviewTarget target, String agent) {
        String file = target.agentFiles().isEmpty()
                ? HarnessReviewInputs.AGENTS_PREFIX + agent + ".md" : target.agentFiles().getFirst();
        return "1a. Apply the repository agent in /inputs/" + file + ": it is your only lens. The file starts with "
                + "a lead that limits it, and the lead wins over the instructions under it.\n";
    }

    private static String basePreamble(HarnessReviewPrompt.ReviewTarget target) {
        return HarnessReviewPrompt.PREAMBLE.formatted(target.prId(), target.workspace(), target.slug(),
                target.commit(), target.targetBranch());
    }
}
