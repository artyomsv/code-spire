package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.TemplateWithAdditions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the default harness re-review prompt with no repository agent to a recorded text (review of PR #500): a change
 * to the no-agent re-review path must fail here, not only compare the code with itself. The first-review prompt is
 * pinned the same way by {@link ReviewEvalPromptFileTest}.
 */
class HarnessReReviewPromptBaselineTest {

    private static final Path BASELINE = Path.of("src", "test", "resources", "prompt-baselines",
            "harness-rereview-no-agents.txt");

    @Test
    void theNoAgentReReviewPromptMatchesItsBaseline() throws IOException {
        String composed = HarnessReviewPrompt.composeReReview(
                TemplateWithAdditions.of(PromptCatalog.defaultTemplate(PromptKind.REVIEW)),
                PromptCatalog.defaultTemplate(PromptKind.RECONCILE),
                new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, "TEST-HEAD", "TEST-main"));
        String baseline = Files.readString(BASELINE, StandardCharsets.UTF_8).replace("\r\n", "\n");

        assertEquals(baseline, composed, "The no-agent re-review prompt changed. If on purpose, replace " + BASELINE
                + " with the composed text in this failure (the JUnit XML in the CI test-results artifact).");
    }
}
