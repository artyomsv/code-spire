package dev.codespire.orchestrator.prompt;

import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptValidation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A lens addition has no variables, so its sample preview needs no review: the renderer answers before it reads one
 * (a plain instance with nothing injected proves it), and shows the addition under its lens base.
 */
class PromptSampleRendererLensTest {

    @Test
    void aLensAdditionPreviewsWithoutReadingTheReview() {
        PromptValidation.PromptPreview preview = new PromptSampleRenderer().render(PromptKind.LENS_SECURITY,
                "- TEST-line", "", "TEST-review-that-does-not-exist");

        assertTrue(preview.system().startsWith("Security lens:"), preview.system());
        assertTrue(preview.system().endsWith("\n- TEST-line"), preview.system());
    }
}
