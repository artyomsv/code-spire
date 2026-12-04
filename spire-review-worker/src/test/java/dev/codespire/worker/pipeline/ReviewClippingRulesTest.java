package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.llm.PromptSize;
import dev.codespire.llm.ReviewPromptBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The API path's rule notes reach the result whether or not anything was cut (review quality increment 4a). */
class ReviewClippingRulesTest {

    private static final ReviewResult PARSED = new ReviewResult(List.of(), "TEST summary", ModelUsage.of("m", 1, 1));
    private static final List<String> NOTES = List.of("`.codespire.d/huge.md` was not read: TEST reason.");

    @Test
    void notesReachAResultWithNothingCut() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, NOTES);

        ReviewResult result = ReviewClipping.apply(PARSED, built, null);

        assertEquals(NOTES, result.ruleNotes());
        assertFalse(result.truncated(), "a note is not a cut");
    }

    @Test
    void notesReachAResultWhoseRulesWereCut() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(),
                Set.of("rules"), PromptSize.WITHIN_DEFAULT, NOTES);

        ReviewResult result = ReviewClipping.apply(PARSED, built, null);

        assertEquals(NOTES, result.ruleNotes());
        assertEquals(List.of("rules"), result.clippedInputs());
    }
}
