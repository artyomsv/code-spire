package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The replay tool in {@code tools/review-eval} reads the default first-review harness prompt as a file, because the
 * prompt is composed in Java and the replay runs without a build. This pins that file to {@link HarnessReviewPrompt}:
 * a changed persona, preamble or locked suffix fails here until the file is replaced.
 */
class ReviewEvalPromptFileTest {

    private static final Path PROMPT_FILE = Path.of("..", "tools", "review-eval", "prompt.txt");

    /** A number no real pull request in the set has, replaced by the file's token after composing. */
    private static final long PR_MARKER = 424242L;

    @Test
    void thePromptFileMatchesTheComposedDefaultPrompt() throws IOException {
        String expected = HarnessReviewPrompt.compose(PromptCatalog.defaultTemplate(PromptKind.REVIEW),
                        new HarnessReviewPrompt.ReviewTarget("{{WORKSPACE}}", "{{SLUG}}", PR_MARKER, "{{HEAD}}",
                                "{{TARGET}}"))
                .replace("#" + PR_MARKER, "#{{PR}}");
        String actual = Files.readString(PROMPT_FILE, StandardCharsets.UTF_8).replace("\r\n", "\n");

        assertEquals(expected, actual, "tools/review-eval/prompt.txt is stale. Replace it with the expected text "
                + "in this failure (the JUnit XML in the CI test-results artifact).");
    }
}
