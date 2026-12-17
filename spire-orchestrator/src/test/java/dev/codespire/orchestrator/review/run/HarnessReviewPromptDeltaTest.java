package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.ReviewRound;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The harness prompt per round (round-aware re-review, slice 2). */
class HarnessReviewPromptDeltaTest {

    private static final String PRIOR = "abcdef1";
    private static final ReviewRound ROUND_TWO = new ReviewRound(2, 3);
    private static final ReviewRound ROUND_THREE = new ReviewRound(3, 3);
    private static final PromptTemplate REVIEW = PromptCatalog.defaultTemplate(PromptKind.REVIEW);
    private static final PromptTemplate RECONCILE = PromptCatalog.defaultTemplate(PromptKind.RECONCILE);

    private static HarnessReviewPrompt.ReviewTarget target(String deltaFrom, ReviewRound round) {
        return new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, "TEST-HEAD", "TEST-main", List.of(),
                false, deltaFrom, round);
    }

    private static final HarnessReviewPrompt.ReviewTarget TODAY =
            new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, "TEST-HEAD", "TEST-main");

    @Test
    void noDeltaIsTodaysPrompt() {
        assertEquals(HarnessReviewPrompt.compose(REVIEW, TODAY), HarnessReviewPrompt.compose(REVIEW, target(null, null)));
    }

    @Test
    void aDeltaReplacesTheMergeBaseCommand() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, target(PRIOR, ROUND_TWO));
        assertTrue(prompt.contains("The whole pull request is:\n"
                + "  base=$(git merge-base 'refs/spire-base/TEST-main' HEAD) && git diff \"$base\" HEAD\n"), prompt);
        assertTrue(prompt.contains("included, is:\n  git diff " + PRIOR + " HEAD\n"), prompt);
        assertFalse(prompt.contains("The change under review is:\n"), prompt);
        assertTrue(prompt.contains("if " + PRIOR + " is not in your checkout, or if a command fails, review the whole"),
                prompt);
        assertTrue(prompt.contains("Read /inputs/context.md first"), "the rules after the diff lines are kept");
    }

    /** Review of PR #535: the overlap, renames and deletions are reviewed; any change outside the PR is the whole PR. */
    @Test
    void aDeltaReviewsThePullRequestsOwnChangeOrTheWholePullRequest() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, target(PRIOR, ROUND_TWO));
        assertTrue(prompt.contains("Review the hunks of the first diff that overlap lines the second diff adds, "
                + "changes or deletes, and every file both diffs rename or delete."), prompt);
        assertTrue(prompt.contains("If the second diff changes anything the first does not (a target branch merge, "
                + "or an earlier change of the pull request undone)"), prompt);
        assertFalse(prompt.contains("never report on it"), prompt);
    }

    /** Review of PR #535: a target branch name is one shell word, whatever it holds. */
    @Test
    void theTargetRefIsQuotedForTheShell() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, new HarnessReviewPrompt.ReviewTarget("TEST-WS",
                "TEST-REPO", 7L, "TEST-HEAD", "release&qa", List.of(), false, PRIOR, ROUND_TWO));
        assertTrue(prompt.contains("git merge-base 'refs/spire-base/release&qa' HEAD"), prompt);
        assertEquals("'refs/spire-base/it'\\''s'", HarnessReviewPrompt.shellQuoted("refs/spire-base/it's"));
    }

    @Test
    void aHeadThatIsNotACommitIdIsIgnored() {
        assertEquals(HarnessReviewPrompt.compose(REVIEW, TODAY),
                HarnessReviewPrompt.compose(REVIEW, target("main; rm -rf /", null)));
    }

    @Test
    void severityFollowsTheLenses() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, target(null, ROUND_THREE));
        String lensesEnd = HarnessReviewPrompt.reviewSystem(
                dev.codespire.contract.llm.TemplateWithAdditions.of(REVIEW));
        assertTrue(prompt.startsWith(lensesEnd + RoundPrompts.SEVERITY), "after every lens, before the preamble");
        assertTrue(prompt.indexOf(RoundPrompts.SEVERITY) < prompt.indexOf("Review pull request #7"), prompt);
        assertTrue(prompt.contains(RoundPrompts.SEVERITY + "\n\n"), prompt);
    }

    @Test
    void reReviewCarriesTheDeltaAndTheAsWrittenRule() {
        String prompt = HarnessReviewPrompt.composeReReview(REVIEW, RECONCILE, target(PRIOR, ROUND_THREE));
        assertTrue(prompt.contains("  git diff " + PRIOR + " HEAD\n"), prompt);
        assertTrue(prompt.contains("define the statuses. " + RoundPrompts.AS_WRITTEN + "\n7. "), prompt);
        assertTrue(prompt.contains(RoundPrompts.SEVERITY), prompt);
    }
}
