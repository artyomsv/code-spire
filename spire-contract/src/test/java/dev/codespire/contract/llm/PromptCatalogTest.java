package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptCatalogTest {

    @Test
    void everyKindHasADefaultTemplateAndPalette() {
        for (PromptKind kind : PromptKind.values()) {
            PromptTemplate def = PromptCatalog.defaultTemplate(kind);
            assertEquals(kind, def.kind());
            assertTrue(!def.system().isBlank(), "system for " + kind);
            assertTrue(!def.body().isBlank(), "body for " + kind);
            assertTrue(!PromptCatalog.palette(kind).isEmpty(), "palette for " + kind);
        }
    }

    @Test
    void defaultBodyReferencesOnlyKnownVariablesAndAllRequiredOnes() {
        for (PromptKind kind : PromptKind.values()) {
            List<String> errors = PromptValidation.validate(
                    kind, PromptCatalog.defaultTemplate(kind).system(),
                    PromptCatalog.defaultTemplate(kind).body());
            assertEquals(List.of(), errors, "default template for " + kind + " must be valid");
        }
    }

    @Test
    void lockedSuffixCarriesSecurityClauseAndOutputContract() {
        String review = PromptCatalog.lockedSystemSuffix(PromptKind.REVIEW);
        assertTrue(review.contains("BEGIN_UNTRUSTED_DATA"), "security clause");
        assertTrue(review.contains("\"findings\""), "review JSON contract");
        assertTrue(PromptCatalog.lockedSystemSuffix(PromptKind.RECONCILE).contains("\"verdicts\""));
        // The follow-up contract must MANDATE fenced code blocks — an earlier "no markdown fences"
        // wording made the model indent code, which Bitbucket renders as plain text (issue: lost formatting).
        String followup = PromptCatalog.lockedSystemSuffix(PromptKind.FOLLOWUP).toLowerCase();
        assertTrue(followup.contains("```"), "follow-up must require fenced code blocks");
    }

    /**
     * The old persona told the model to trade recall for precision and to leave out anything it was
     * unsure of; the reviewer then stopped after the first finding. Noise is now held by the failure
     * scenario every finding must name, not by an instruction to stay quiet.
     */
    @Test
    void theReviewPersonaNoLongerTradesRecallForPrecision() {
        String system = PromptCatalog.defaultTemplate(PromptKind.REVIEW).system();
        assertFalse(system.contains("precision over recall"), system);
        assertFalse(system.contains("leave it out"), system);
        assertFalse(system.contains("Judge only what the diff shows"), system);
        assertTrue(system.contains("You are Code Spire"), "the product-name literal CLAUDE.md counts");
        assertTrue(system.contains("failure scenario"), "the noise control that replaces 'leave it out'");
    }

    /** The lenses are locked text before the suffix, so no persona override can drop one. */
    @Test
    void theReviewLockedTextCarriesFourLensesBeforeTheSuffix() {
        String locked = PromptCatalog.lockedText(PromptKind.REVIEW);
        for (String heading : List.of("Security lens", "Correctness and design lens", "Rules lens",
                "Tests and docs lens")) {
            assertTrue(locked.contains(heading), heading);
        }
        assertTrue(locked.indexOf("Tests and docs lens") < locked.indexOf("BEGIN_UNTRUSTED_DATA"),
                "the lenses come before the security clause and contract");
        assertTrue(locked.endsWith(PromptCatalog.lockedSystemSuffix(PromptKind.REVIEW)), "the suffix stays last");
        assertEquals(PromptCatalog.lockedSystemSuffix(PromptKind.RECONCILE), PromptCatalog.lockedText(PromptKind.RECONCILE));
        assertEquals(PromptCatalog.lockedSystemSuffix(PromptKind.FOLLOWUP), PromptCatalog.lockedText(PromptKind.FOLLOWUP));
    }

    @Test
    void theReviewContractOffersRulesAndNoLongerWelcomesAnEmptyArray() {
        String suffix = PromptCatalog.lockedSystemSuffix(PromptKind.REVIEW);
        assertTrue(suffix.contains("|RULES|"), suffix);
        assertTrue(suffix.contains("An empty findings array is valid only when no lens found anything"), suffix);
        assertFalse(suffix.contains("welcome"), suffix);
        // The e2e LLM mock tells the review call apart by this phrase (LlmMockContractTest).
        assertTrue(suffix.contains("one-paragraph overall assessment"), suffix);
    }

    @Test
    void reviewRequiresDiff() {
        PromptVariable diff = PromptCatalog.palette(PromptKind.REVIEW).stream()
                .filter(v -> v.name().equals("diff")).findFirst().orElseThrow();
        assertTrue(diff.required());
        assertTrue(diff.fenced());
    }

    @Test
    void diffKindIsTheOnlyLiteral() {
        for (PromptKind kind : PromptKind.values()) {
            for (PromptVariable v : PromptCatalog.palette(kind)) {
                assertEquals(v.name().equals("diff_kind"), !v.fenced(),
                        v.name() + " fenced flag");
            }
        }
    }
}
