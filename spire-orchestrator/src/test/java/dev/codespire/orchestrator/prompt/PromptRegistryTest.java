package dev.codespire.orchestrator.prompt;

import io.quarkus.test.security.TestSecurity;
import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class PromptRegistryTest {

    @Inject
    PromptRegistry registry;

    @Test
    void effectiveFallsBackToDefaultWhenNotCustomized() {
        registry.reset(PromptKind.RECONCILE);
        PromptView view = registry.effective(PromptKind.RECONCILE);
        assertFalse(view.customized());
        assertFalse(view.body().isBlank());
        assertTrue(view.lockedSuffixPreview().contains("\"verdicts\""));
    }

    /** Settings → Prompts shows the locked lens bases read-only, under the editable persona. */
    @Test
    void theReviewViewShowsTheLensBasesAsLockedText() {
        PromptView view = registry.effective(PromptKind.REVIEW);
        assertEquals(PromptCatalog.lockedText(PromptKind.REVIEW), view.lockedSuffixPreview());
        assertTrue(view.lockedSuffixPreview().contains(PromptCatalog.reviewLenses()));
    }

    @Test
    void savedTemplateIsReturnedAndResettable() {
        registry.save(PromptKind.REVIEW, "custom sys", "custom body {{diff}}");
        PromptView view = registry.effective(PromptKind.REVIEW);
        assertTrue(view.customized());
        assertEquals("custom body {{diff}}", view.body());
        assertTrue(registry.customized(PromptKind.REVIEW).isPresent());

        assertTrue(registry.reset(PromptKind.REVIEW));
        assertFalse(registry.effective(PromptKind.REVIEW).customized());
        assertFalse(registry.reset(PromptKind.REVIEW)); // already gone
    }
}
