package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The decided-findings rule is in a harness prompt only when the prepare wrote that file (declined findings). */
class HarnessReviewPromptDecidedTest {

    private static final PromptTemplate REVIEW =
            new PromptTemplate(PromptKind.REVIEW, "TEST-system", "TEST-body {{diff}}");
    private static final PromptTemplate RECONCILE =
            new PromptTemplate(PromptKind.RECONCILE, "TEST-reconcile-system", "TEST-reconcile-body {{prior_findings}}");

    private static HarnessReviewPrompt.ReviewTarget target(boolean decided) {
        return new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, "TEST-HEAD", "TEST-main", List.of(),
                decided);
    }

    @Test
    void aReviewWithTheFileNamesIt() {
        String prompt = HarnessReviewPrompt.compose(REVIEW, target(true));

        assertTrue(prompt.contains("5a. /inputs/decided-findings.md"), prompt);
        assertTrue(prompt.indexOf("5. Never edit") < prompt.indexOf("5a. "), "after rule 5");
    }

    @Test
    void aReReviewWithTheFileNamesIt() {
        assertTrue(HarnessReviewPrompt.composeReReview(REVIEW, RECONCILE, target(true))
                .contains("5a. /inputs/decided-findings.md"));
    }

    @Test
    void withoutTheFileThePromptDoesNotNameIt() {
        assertFalse(HarnessReviewPrompt.compose(REVIEW, target(false)).contains("decided-findings"));
    }
}
