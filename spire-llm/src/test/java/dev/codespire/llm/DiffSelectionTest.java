package dev.codespire.llm;

import dev.codespire.contract.llm.PromptClipping;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.DiffRenderer;
import dev.codespire.diff.TokenBudget;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A REVIEW diff cut at file boundaries: what goes in, what is skipped, and what is named. */
class DiffSelectionTest {

    /** A git-style diff of one added file of {@code lines} lines. */
    static String fileDiff(String path, int lines) {
        StringBuilder diff = new StringBuilder("diff --git a/" + path + " b/" + path + "\n--- a/" + path
                + "\n+++ b/" + path + "\n@@ -1,1 +1," + lines + " @@\n");
        for (int i = 0; i < lines; i++) {
            diff.append("+TEST line ").append(i).append('\n');
        }
        return diff.toString();
    }

    private static List<FilePatch> patches(String... diffs) {
        return UnifiedDiffParser.parse(String.join("", diffs));
    }

    @Test
    void everythingThatFitsGoesInWhole() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-A.java", 10), fileDiff("src/TEST-B.java", 10));

        DiffSelection selection = DiffSelection.byFile(patches, 24_000);

        assertEquals(DiffRenderer.render(patches), selection.text(), "byte for byte, with no note");
        assertFalse(selection.text().contains(DiffSelection.OMITTED_HEADING));
        assertTrue(selection.omittedFiles().isEmpty());
    }

    @Test
    void anOversizedFileIsSkippedAndLaterFilesStillGoIn() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-big.lock", 2_000), fileDiff("src/TEST-small.java", 10));

        DiffSelection selection = DiffSelection.byFile(patches, 1_000);

        assertEquals(List.of("src/TEST-big.lock"), selection.omittedFiles());
        assertTrue(selection.text().contains("## File: 'src/TEST-small.java'"), "the later file is reviewed");
        assertFalse(selection.text().contains("## File: 'src/TEST-big.lock'"), "the skipped file is not sent in part");
        assertTrue(selection.text().contains(DiffSelection.OMITTED_HEADING + "\n\n- src/TEST-big.lock\n"),
                selection.text());
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 1_000);
    }

    @Test
    void whenNoWholeFileFitsTheFirstIsClippedInsideAndStillNamed() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-first.java", 2_000), fileDiff("src/TEST-second.java", 2_000));

        DiffSelection selection = DiffSelection.byFile(patches, 1_000);

        assertTrue(selection.text().startsWith("## File: 'src/TEST-first.java'"), selection.text().substring(0, 60));
        assertTrue(selection.text().contains(PromptClipping.TRUNCATION_MARKER + "\n\n" + DiffSelection.OMITTED_HEADING),
                "the note follows the clipped file");
        assertTrue(selection.text().contains("- src/TEST-first.java (shown only in part)\n- src/TEST-second.java\n"),
                selection.text());
        assertEquals(List.of("src/TEST-first.java", "src/TEST-second.java"), selection.omittedFiles(),
                "a file the model saw only the start of is named too");
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 1_000);
    }

    @Test
    void filesKeepTheirOrder() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-1.java", 10), fileDiff("src/TEST-big.lock", 2_000),
                fileDiff("src/TEST-2.java", 10));

        String text = DiffSelection.byFile(patches, 1_000).text();

        assertTrue(text.indexOf("TEST-1.java") < text.indexOf("TEST-2.java"));
    }

    // ---- the note naming the files left out (PR B design, part 5) ----

    @Test
    void theNoteTellsTheModelItHasNotSeenTheLeftOutFiles() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-big.lock", 2_000), fileDiff("src/TEST-small.java", 10));

        String text = DiffSelection.byFile(patches, 1_000).text();

        assertTrue(text.contains("you have not seen their changes"), text);
        assertTrue(text.contains("was not propagated to them"), text);
        assertTrue(text.indexOf("## File: 'src/TEST-small.java'") < text.indexOf(DiffSelection.OMITTED_HEADING),
                "the note comes after the files, at the end of the diff");
    }

    @Test
    void roomForTheNoteCanPushOutAFileThatFitAlone() {
        String small = fileDiff("src/TEST-small.java", 100); // about 540 tokens: room for a note beside it
        int exactFit = TokenBudget.estimateTokens(DiffRenderer.render(UnifiedDiffParser.parse(small)));
        List<FilePatch> patches = patches(fileDiff("src/TEST-big.lock", 2_000), small);

        DiffSelection selection = DiffSelection.byFile(patches, exactFit);

        assertEquals(List.of("src/TEST-big.lock", "src/TEST-small.java"), selection.omittedFiles(),
                "without the note the small file fits exactly; with it, it does not");
        assertTrue(selection.text().contains("- src/TEST-small.java\n"), selection.text());
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= exactFit, "files and note within the budget");
    }

    /**
     * Review of PR #510 (beaver M-1): with the note reserved, the room left for a clipped file can be smaller than the
     * clip marker, which is sent whole. Every budget the marker fits in must stay within the budget, and a note that is
     * sent must be sent whole, so the renderer never clips its last instruction away.
     */
    @Test
    void everyBudgetFromTheMarkerUpIsKeptAndANoteIsSentWhole() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-big.lock", 2_000));
        int marker = TokenBudget.estimateTokens(PromptClipping.TRUNCATION_MARKER);

        for (int budget = marker; budget <= 400; budget++) {
            String text = DiffSelection.byFile(patches, budget).text();

            assertTrue(TokenBudget.estimateTokens(text) <= budget, "budget " + budget);
            if (text.contains(DiffSelection.OMITTED_HEADING)) {
                assertTrue(text.endsWith("was not updated."), "budget " + budget + ": the note is whole");
            }
        }
    }

    @Test
    void theNoteListsFiftyPathsThenCountsTheRest() {
        String[] diffs = new String[63];
        diffs[0] = fileDiff("src/TEST-small.java", 10);
        for (int i = 1; i <= 62; i++) {
            diffs[i] = fileDiff("src/TEST-big-" + i + ".lock", 300); // about 1,400 tokens each: none fits
        }

        DiffSelection selection = DiffSelection.byFile(patches(diffs), 1_000);

        assertEquals(62, selection.omittedFiles().size(), "every left-out file is still named to the summary");
        assertTrue(selection.text().contains("- src/TEST-big-50.lock\n"), selection.text());
        assertFalse(selection.text().contains("- src/TEST-big-51.lock\n"), selection.text());
        assertTrue(selection.text().contains("- and 12 more\n"), selection.text());
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 1_000);
    }
}
