package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.AgentPrompts;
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
 * The replay tool reads one prompt file per built-in agent for its per-agent mode (review agents, increment 3): the
 * product's own {@link HarnessAgentPrompt#composeAgent} text for a first review with no slice, with the placeholders
 * {@code tools/review-eval/prompt.txt} uses. This pins each file, as {@link ReviewEvalPromptFileTest} pins that one.
 */
class ReviewEvalAgentPromptFilesTest {

    private static final Path PROMPTS = Path.of("..", "tools", "review-eval", "prompts", "agents");

    /** A number no real pull request in the set has, replaced by the file's token after composing. */
    private static final long PR_MARKER = 424242L;

    @Test
    void eachAgentPromptFileMatchesTheComposedPrompt() throws IOException {
        TemplateWithAdditions review = TemplateWithAdditions.of(PromptCatalog.defaultTemplate(PromptKind.REVIEW));
        HarnessReviewPrompt.ReviewTarget target = new HarnessReviewPrompt.ReviewTarget("{{WORKSPACE}}", "{{SLUG}}",
                PR_MARKER, "{{HEAD}}", "{{TARGET}}");
        for (String agent : AgentPrompts.BUILT_IN_ORDER) {
            String expected = HarnessAgentPrompt.composeAgent(review, target,
                    new HarnessAgentPrompt.AgentRun(agent, "", false)).replace("#" + PR_MARKER, "#{{PR}}");
            String actual = Files.readString(PROMPTS.resolve(agent + ".txt"), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");

            assertEquals(expected, actual, "tools/review-eval/prompts/agents/" + agent + ".txt is stale. Replace it "
                    + "with the expected text in this failure (the JUnit XML in the CI test-results artifact).");
        }
    }
}
