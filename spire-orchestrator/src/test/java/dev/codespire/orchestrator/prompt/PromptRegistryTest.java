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

    /** The REVIEW view at a repository shows that repository's lens additions under the lenses, as its reviews get them. */
    @Test
    void theReviewViewShowsTheScopesLensAdditions() {
        registry.save(PromptKind.LENS_RULES, "acme/view-test", "- TEST-view-rule", "");
        try {
            String locked = registry.effective(PromptKind.REVIEW, "acme/view-test").lockedSuffixPreview();
            assertTrue(locked.contains("\n- TEST-view-rule\n"), locked);
            assertTrue(locked.indexOf("Rules lens:") < locked.indexOf("- TEST-view-rule"), locked);
            assertFalse(registry.effective(PromptKind.REVIEW, PromptScope.GLOBAL).lockedSuffixPreview()
                    .contains("TEST-view-rule"));
        } finally {
            registry.reset(PromptKind.LENS_RULES, "acme/view-test");
        }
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
