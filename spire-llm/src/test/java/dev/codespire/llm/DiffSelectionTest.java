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
        assertTrue(selection.text().contains("- src/TEST-small.java (shown only in part)\n"),
                "the large lock file is packed last, so the code file is the one clipped: " + selection.text());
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

    /**
     * Review of PR #513 (mole): large documents are packed last, so more than the cap of them can precede, in diff
     * order, the code file that is shown only in part; the note still names it, first, and the rest fill the cap.
     */
    @Test
    void theFileShownInPartIsNamedEvenBehindMoreThanFiftyLargeDocs() {
        String[] diffs = new String[61];
        for (int i = 0; i < 60; i++) {
            diffs[i] = fileDiff("docs/TEST-doc-" + i + ".md", 500); // over the late-doc bound: packed last
        }
        diffs[60] = fileDiff("src/TEST-big.java", 2_000); // no whole file fits: this one is clipped

        DiffSelection selection = DiffSelection.byFile(patches(diffs), 2_000);

        assertTrue(selection.text().startsWith("## File: 'src/TEST-big.java'"), selection.text().substring(0, 60));
        assertTrue(selection.text().contains("\n\n- src/TEST-big.java (shown only in part)\n- docs/TEST-doc-0.md\n"),
                selection.text());
        assertTrue(selection.text().contains("- docs/TEST-doc-48.md\n"), selection.text());
        assertFalse(selection.text().contains("- docs/TEST-doc-49.md\n"), selection.text());
        assertTrue(selection.text().contains("- and 11 more\n"), selection.text());
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 2_000);
    }

    // ---- large documents are packed last (cut diff order design, recommendation g) ----

    /** A git-style diff of one added file whose rendered diff is estimated at exactly {@code tokens} tokens. */
    static String sizedDiff(String path, int tokens) {
        String head = "diff --git a/" + path + " b/" + path + "\n--- a/" + path + "\n+++ b/" + path
                + "\n@@ -1,1 +1,1 @@\n+";
        int bare = DiffRenderer.render(UnifiedDiffParser.parse(head + "\n")).length();
        for (int pad = Math.max(0, (int) ((tokens - 1) * 3.2) - bare - 2); ; pad++) {
            String diff = head + "x".repeat(pad) + "\n";
            int cost = TokenBudget.estimateTokens(DiffRenderer.render(UnifiedDiffParser.parse(diff)));
            if (cost == tokens) {
                return diff;
            }
            assertTrue(cost < tokens, "no padding renders " + path + " at " + tokens + " tokens");
        }
    }

    @Test
    void aLargeDocIsPackedLastSoALaterCodeFileIsKept() {
        List<FilePatch> patches = patches(sizedDiff("docs/TEST-big.md", 3_000), sizedDiff("src/TEST-A.java", 500));

        DiffSelection selection = DiffSelection.byFile(patches, 3_200);

        assertEquals(List.of("docs/TEST-big.md"), selection.omittedFiles(), "in diff order the doc took the budget");
        assertTrue(selection.text().startsWith("## File: 'src/TEST-A.java'"), selection.text());
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 3_200);
    }

    @Test
    void aLargeCodeFileKeepsItsPlace() {
        List<FilePatch> patches = patches(sizedDiff("src/TEST-big.java", 3_000), sizedDiff("src/TEST-A.java", 500));

        DiffSelection selection = DiffSelection.byFile(patches, 3_200);

        assertEquals(List.of("src/TEST-A.java"), selection.omittedFiles(), "only a document moves");
    }

    @Test
    void aDocOfTheBoundKeepsItsPlaceAndOneTokenMoreMovesIt() {
        int bound = DocFiles.LATE_DOC_TOKENS;
        List<FilePatch> atBound = patches(sizedDiff("docs/TEST-doc.md", bound), sizedDiff("src/TEST-A.java", 500));
        List<FilePatch> over = patches(sizedDiff("docs/TEST-doc.md", bound + 1), sizedDiff("src/TEST-A.java", 500));

        assertEquals(List.of("src/TEST-A.java"), DiffSelection.byFile(atBound, 2_300).omittedFiles(),
                "a doc of 2,000 tokens is packed in its place");
        assertEquals(List.of("docs/TEST-doc.md"), DiffSelection.byFile(over, 2_300).omittedFiles(),
                "a doc of 2,001 tokens is packed last");
    }

    @Test
    void aSmallDocKeepsItsPlace() {
        List<FilePatch> patches = patches(sizedDiff("docs/TEST-small.md", 500), sizedDiff("src/TEST-A.java", 600));

        DiffSelection selection = DiffSelection.byFile(patches, 1_000);

        assertEquals(List.of("src/TEST-A.java"), selection.omittedFiles());
        assertTrue(selection.text().startsWith("## File: 'docs/TEST-small.md'"), selection.text());
    }

    @Test
    void keptFilesAreSentInDiffOrderWhenALateDocSatBetweenThem() {
        List<FilePatch> patches = patches(fileDiff("src/TEST-1.java", 10), sizedDiff("docs/TEST-big.md", 2_500),
                fileDiff("src/TEST-2.java", 10), sizedDiff("src/TEST-huge.java", 5_000));

        DiffSelection selection = DiffSelection.byFile(patches, 3_000);
        String text = selection.text();

        assertEquals(List.of("src/TEST-huge.java"), selection.omittedFiles(), "the late doc still fits after the code");
        assertTrue(text.indexOf("## File: 'src/TEST-1.java'") < text.indexOf("## File: 'docs/TEST-big.md'"), text);
        assertTrue(text.indexOf("## File: 'docs/TEST-big.md'") < text.indexOf("## File: 'src/TEST-2.java'"), text);
    }

    @Test
    void leftOutFilesAreNamedInDiffOrder() {
        List<FilePatch> patches = patches(sizedDiff("docs/TEST-big.md", 3_000), sizedDiff("src/TEST-A.java", 500),
                sizedDiff("src/TEST-huge.java", 5_000));

        DiffSelection selection = DiffSelection.byFile(patches, 1_000);

        assertEquals(List.of("docs/TEST-big.md", "src/TEST-huge.java"), selection.omittedFiles());
        assertTrue(selection.text().contains("- docs/TEST-big.md\n- src/TEST-huge.java\n"), selection.text());
    }

    @Test
    void nothingCutWithALargeDocFirstIsTheRenderedDiffByteForByte() {
        List<FilePatch> patches = patches(sizedDiff("docs/TEST-big.md", 3_000), fileDiff("src/TEST-A.java", 10));

        DiffSelection selection = DiffSelection.byFile(patches, 24_000);

        assertEquals(DiffRenderer.render(patches), selection.text());
        assertTrue(selection.omittedFiles().isEmpty());
    }

    @Test
    void whenNoWholeFileFitsTheFirstInPackingOrderIsClippedAndMarked() {
        List<FilePatch> patches = patches(sizedDiff("docs/TEST-big.md", 3_000), sizedDiff("src/TEST-huge.java", 5_000));

        DiffSelection selection = DiffSelection.byFile(patches, 1_000);

        assertTrue(selection.text().startsWith("## File: 'src/TEST-huge.java'"), selection.text().substring(0, 60));
        assertTrue(selection.text().contains("- docs/TEST-big.md\n- src/TEST-huge.java (shown only in part)\n"),
                selection.text());
        assertEquals(List.of("docs/TEST-big.md", "src/TEST-huge.java"), selection.omittedFiles());
        assertTrue(TokenBudget.estimateTokens(selection.text()) <= 1_000);
    }
}
