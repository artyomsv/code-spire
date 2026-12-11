package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.llm.RoundPrompts;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The harness prompt per round (round-aware re-review, slice 2). */
class HarnessReviewPromptDeltaTest {

    private static final String PRIOR = "abcdef1";
    private static final PromptTemplate REVIEW = PromptCatalog.defaultTemplate(PromptKind.REVIEW);
    private static final PromptTemplate RECONCILE = PromptCatalog.defaultTemplate(PromptKind.RECONCILE);

    private static HarnessReviewPrompt.ReviewTarget target(String deltaFrom, boolean majorBlocks) {
        return new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, "TEST-HEAD", "TEST-main", List.of(),
                false, deltaFrom, majorBlocks);
    }

    private static final HarnessReviewPrompt.ReviewTarget TODAY =
            new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, "TEST-HEAD", "TEST-main");

    @Test
    void noDeltaIsTodaysPrompt() {
        assertEquals(HarnessReviewPrompt.compose(REVIEW, TODAY), HarnessReviewPrompt.compose(REVIEW, target(null, false)));
    }

    @Test
    void aDeltaReplacesTheMergeBaseCommand() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, target(PRIOR, false));
        assertTrue(prompt.contains("The change under review in this round is what changed since then:\n  git diff "
                + PRIOR + " HEAD\n"), prompt);
        assertFalse(prompt.contains("The change under review is:\n"), prompt);
        assertTrue(prompt.contains("If " + PRIOR + " is not in your checkout, review the whole change instead:\n"
                + "  git diff $(git merge-base refs/spire-base/TEST-main HEAD) HEAD\n"), prompt);
        assertTrue(prompt.contains("Read /inputs/context.md first"), "the rules after the diff lines are kept");
    }

    @Test
    void aHeadThatIsNotACommitIdIsIgnored() {
        assertEquals(HarnessReviewPrompt.compose(REVIEW, TODAY),
                HarnessReviewPrompt.compose(REVIEW, target("main; rm -rf /", false)));
    }

    @Test
    void severityFollowsTheLenses() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, target(null, true));
        assertTrue(prompt.indexOf(RoundPrompts.SEVERITY) < prompt.indexOf("Review pull request #7"), prompt);
        assertTrue(prompt.contains(RoundPrompts.SEVERITY + "\n\n"), prompt);
    }

    @Test
    void reReviewCarriesTheDeltaAndTheAsWrittenRule() {
        String prompt = HarnessReviewPrompt.composeReReview(REVIEW, RECONCILE, target(PRIOR, true));
        assertTrue(prompt.contains("  git diff " + PRIOR + " HEAD\n"), prompt);
        assertTrue(prompt.contains("define the statuses. " + RoundPrompts.AS_WRITTEN + "\n7. "), prompt);
        assertTrue(prompt.contains(RoundPrompts.SEVERITY), prompt);
    }
}
