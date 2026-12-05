package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rule file notes at the top of a posted summary (review quality increment 4a). */
class PartialReviewNoteRulesTest {

    private static final ReviewResult COMPLETE = new ReviewResult(List.of(), "TEST summary", ModelUsage.of("m", 1, 1));

    @Test
    void aReviewWithNoRuleNotesSaysNothing() {
        assertEquals("", PartialReviewNote.markdown(COMPLETE));
    }

    @Test
    void ruleNotesAreListedEvenWhenNothingWasCut() {
        String note = PartialReviewNote.markdown(COMPLETE.withRuleNotes(
                List.of("`.codespire.d/huge.md` was not read: a rule file is at most 32 KiB.")));

        assertEquals("> **Rule files:**\n>\n> - `.codespire.d/huge.md` was not read: a rule file is at most 32 KiB.\n\n",
                note);
    }

    @Test
    void ruleNotesFollowAPartialReviewNote() {
        ReviewResult cut = COMPLETE.withTruncated(true).withClippedInputs(List.of("rules"))
                .withRuleNotes(List.of("`.codespire.d/big.md` was not sent: the rules budget for this review was full."));

        String note = PartialReviewNote.markdown(cut);

        assertTrue(note.startsWith("> **Note:** some background did not fit"), note);
        assertTrue(note.contains("repository rule files"), note);
        assertTrue(note.indexOf("Every changed line was reviewed") < note.indexOf("**Rule files:**"), note);
    }

    /** The inputs not read follow the rule files, under their own heading (6a). */
    @Test
    void inputNotesFollowTheRuleNotes() {
        String note = PartialReviewNote.markdown(COMPLETE
                .withRuleNotes(List.of("`.codespire.d/huge.md` was not read: TEST."))
                .withInputNotes(List.of("The code scanning alerts were not read: TEST.")));

        assertEquals("> **Rule files:**\n>\n> - `.codespire.d/huge.md` was not read: TEST.\n\n"
                + "> **Inputs not read:**\n>\n> - The code scanning alerts were not read: TEST.\n\n", note);
    }

    /** The findings left out for naming no failure scenario are counted in the summary (7a). */
    @Test
    void unprovenFindingsAreCounted() {
        assertEquals("", PartialReviewNote.unproven(0));
        assertEquals("> **Note:** 1 finding was left out because it named no concrete failure scenario.\n\n",
                PartialReviewNote.unproven(1));
        assertEquals("> **Note:** 3 findings were left out because they named no concrete failure scenario.\n\n",
                PartialReviewNote.markdown(COMPLETE.withUnprovenDropped(List.of(), 3)));
    }

    /** The findings the review's self-check removed are counted in the summary (7b). */
    @Test
    void selfCheckRemovalsAreCounted() {
        assertEquals("", PartialReviewNote.verified(0));
        assertEquals("> **Note:** the review's self-check removed 1 finding it could not confirm against the code.\n\n",
                PartialReviewNote.verified(1));
        assertEquals("> **Note:** the review's self-check removed 4 findings it could not confirm against the code."
                + "\n\n", PartialReviewNote.markdown(COMPLETE.withVerifyDropped(4)));
    }

    @Test
    void manyNotesAreCappedWithACount() {
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < PartialReviewNote.MAX_LISTED + 3; i++) {
            notes.add("`TEST-" + i + ".md` was not read.");
        }

        String note = PartialReviewNote.markdown(COMPLETE.withRuleNotes(notes));

        assertTrue(note.contains("and 3 more notes."), note);
        assertEquals(PartialReviewNote.MAX_LISTED, note.split("\n> - ", -1).length - 1);
    }
}
