package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptValidationTest {

    @Test
    void unknownVariableIsRejected() {
        List<String> errors = PromptValidation.validate(PromptKind.REVIEW,
                "instructions", "review this {{diff}} and {{banana}}");
        assertTrue(errors.stream().anyMatch(e -> e.contains("banana")), errors.toString());
    }

    @Test
    void missingRequiredVariableIsRejected() {
        List<String> errors = PromptValidation.validate(PromptKind.REVIEW,
                "instructions", "no diff here, just {{pr_title}}");
        assertTrue(errors.stream().anyMatch(e -> e.contains("diff")), errors.toString());
    }

    @Test
    void variableInSystemIsRejected() {
        List<String> errors = PromptValidation.validate(PromptKind.REVIEW,
                "you review {{diff}}", "{{diff}}");
        assertTrue(errors.stream().anyMatch(e -> e.toLowerCase().contains("system")), errors.toString());
    }

    @Test
    void validTemplatePasses() {
        assertEquals(List.of(), PromptValidation.validate(PromptKind.REVIEW,
                "you are a reviewer", "review {{pr_title}} and {{diff}}"));
    }

    @Test
    void previewAnnotatesSlotsAndAppendsLockedSuffix() {
        PromptValidation.PromptPreview p = PromptValidation.preview(PromptKind.REVIEW,
                "you are a reviewer", "review {{diff}}");
        assertTrue(p.user().contains("«diff"), p.user());
        assertTrue(p.system().contains("you are a reviewer"));
        assertTrue(p.system().contains("BEGIN_UNTRUSTED_DATA"), "locked suffix in system");
    }

    /** A lens addition is plain lines: no variables, no body, and a length an addition cannot exceed. */
    @Test
    void aLensAdditionTakesNoVariablesAndNoBody() {
        assertEquals(List.of(), PromptValidation.validate(PromptKind.LENS_SECURITY, "- TEST-check this", ""));
        assertEquals(List.of("A lens addition has no body."),
                PromptValidation.validate(PromptKind.LENS_SECURITY, "- TEST-check this", "TEST-body"));
        assertTrue(PromptValidation.validate(PromptKind.LENS_RULES, "- TEST {{diff}}", "").getFirst()
                .contains("{{diff}}"));
        assertEquals(List.of(), PromptValidation.validate(PromptKind.LENS_TESTS,
                "x".repeat(PromptValidation.LENS_ADDITION_MAX_CHARS), ""));
        assertEquals(List.of("A lens addition is at most 2000 characters."), PromptValidation.validate(
                PromptKind.LENS_TESTS, "x".repeat(PromptValidation.LENS_ADDITION_MAX_CHARS + 1), ""));
    }

    @Test
    void aLensPreviewShowsTheAdditionUnderItsBase() {
        PromptValidation.PromptPreview p = PromptValidation.preview(PromptKind.LENS_CORRECTNESS, "- TEST-line", "");
        assertEquals(PromptCatalog.lensBase(PromptKind.LENS_CORRECTNESS) + "\n" + PromptCatalog.ADDITION_LEAD + "\n- TEST-line",
                p.system());
    }

    /** The preview shows what the model gets: the lens bases follow the edited persona. */
    @Test
    void theReviewPreviewShowsTheLensBases() {
        PromptValidation.PromptPreview p = PromptValidation.preview(PromptKind.REVIEW,
                "TEST-persona", "review {{diff}}");
        assertTrue(p.system().contains(PromptCatalog.reviewLenses()), p.system());
    }
}
