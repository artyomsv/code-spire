package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The listed note of findings not posted: one bounded, escaped line per finding (moved from NewFindingScopeTest). */
class DroppedFindingsNoteTest {

    /** The excerpt is built in one pass that stops at the cut: a huge run of spaces costs no more than the output. */
    @Test
    void aHugeRunOfSpacesIsCutQuickly() {
        String message = "a" + " ".repeat(500_000) + "b";

        String shown = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> DroppedFindingsNote.oneLine(message));

        // Only the first 4,000 characters are read; their trailing blanks say nothing, so the excerpt is "a" and a cut.
        assertEquals("a…", shown);
    }

    /** Every line break moves the cursor on, NEL (U+0085) included, which Character.isWhitespace does not name. */
    @Test
    void aNextLineCharacterEndsAndDoesNotHang() {
        String shown = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> DroppedFindingsNote.oneLine("a\u0085b c\r\n  d"));

        assertEquals("a b c d", shown);
    }

    /** An emoji across the 4,000-unit input limit is dropped whole, never half of it. */
    @Test
    void theInputCutNeverSplitsACharacter() {
        String message = "a\n" + " ".repeat(3_997) + "😀";

        assertEquals("a…", DroppedFindingsNote.oneLine(message));
    }

    /** Blanks before a line break are dropped before they are counted, so they never push text past the cut. */
    @Test
    void blanksBeforeALineBreakDoNotCountTowardTheCut() {
        assertEquals("a b", DroppedFindingsNote.oneLine("a" + " ".repeat(199) + "\nb"));
    }
    /** A real tab and a literal backslash-t must not show as the same file. */
    @Test
    void aLiteralBackslashIsEscapedToo() {
        assertEquals("a\\tb", DroppedFindingsNote.visible("a\tb"));
        assertEquals("a\\\\tb", DroppedFindingsNote.visible("a\\tb"));
    }

    /** The path is cut too, keeping its end, so the file name stays visible and the note stays bounded. */
    @Test
    void aLongPathIsCutFromItsStart() {
        String shown = DroppedFindingsNote.visible("d/".repeat(300) + "TestA.java");

        assertTrue(shown.matches("…[0-9a-f]{8}…(d/){90}TestA\\.java"), shown);
        assertEquals(DroppedFindingsNote.PATH_CHARS, shown.codePointCount(0, shown.length()));
    }

    /** Two long paths with the same end show different labels: the tag comes from the whole path (artyomsv/code-spire#529, item 5). */
    @Test
    void twoLongPathsWithTheSameEndShowDifferentLabels() {
        String end = "d/".repeat(300) + "TestA.java";

        assertNotEquals(DroppedFindingsNote.visible("a/" + end), DroppedFindingsNote.visible("b/" + end));
    }

    @Test
    void aPathWithABacktickIsShownAsIs() {
        assertEquals("``a`b.java:3``", DroppedFindingsNote.codeSpan("a`b.java:3"));
        assertEquals("`` `a.java ``", DroppedFindingsNote.codeSpan("`a.java"));
    }

    /** The findings a bound left out, in their order; a kept one is skipped wherever it sits. */
    @Test
    void droppedKeepsTheOrderAndSkipsTheKept() {
        Finding first = finding(1, Severity.MINOR);
        Finding kept = finding(2, Severity.MAJOR);
        Finding second = finding(3, Severity.NIT);

        assertEquals(List.of(first, second), DroppedFindingsNote.dropped(List.of(first, kept, second), List.of(kept)));
    }

    @Test
    void linesKeepTheirFormatAndCountPastTheCap() {
        List<Finding> dropped = new ArrayList<>();
        for (int line = 1; line <= DroppedFindingsNote.LISTED + 2; line++) {
            dropped.add(finding(line, Severity.MINOR));
        }

        String lines = DroppedFindingsNote.lines(dropped);

        assertTrue(lines.startsWith("\n> - `src/TEST-A.java:1` (Minor): TEST message\n> - `src/TEST-A.java:2`"), lines);
        assertEquals(DroppedFindingsNote.LISTED, lines.lines().filter(l -> l.startsWith("> - `")).count(), lines);
        assertTrue(lines.endsWith("\n> - and 2 more"), lines);
        assertEquals("", DroppedFindingsNote.lines(List.of()));
    }

    /** The budget counts the drawn lead and lines too, so a list that would push the body over it is not kept. */
    @Test
    void fitsCountsTheLeadAndLinesAgainstTheBodyBudget() {
        List<Finding> dropped = List.of(finding(1, Severity.MINOR));
        int room = NewFindingScope.BODY_BUDGET - " It is listed here:".length()
                - DroppedFindingsNote.lines(dropped).length();

        assertTrue(DroppedFindingsNote.fits("s".repeat(room), dropped));
        assertFalse(DroppedFindingsNote.fits("s".repeat(room + 1), dropped));
    }

    /** The list is drawn right after the summary; an older stored result draws its summary alone. */
    @Test
    void summaryAndListDrawsTheListAfterTheSummary() {
        ReviewResult old = new ReviewResult(List.of(), "TEST summary", null);
        ReviewResult listed = old.withListed(List.of(finding(1, Severity.NIT)));

        assertEquals("TEST summary", DroppedFindingsNote.summaryAndList(old));
        assertEquals("TEST summary It is listed here:\n> - `src/TEST-A.java:1` (Nit): TEST message",
                DroppedFindingsNote.summaryAndList(listed));
        assertEquals("", DroppedFindingsNote.summaryAndList(new ReviewResult(List.of(), null, null)));
    }

    /** The lead is drawn after the filter: none for an emptied list, and it agrees in number with what is left. */
    @Test
    void theLeadIsDrawnOnlyOverAListAndAgreesInNumber() {
        String several = DroppedFindingsNote.drawn(List.of(finding(1, Severity.NIT), finding(2, Severity.NIT)));

        assertEquals("", DroppedFindingsNote.drawn(List.of()));
        assertTrue(DroppedFindingsNote.drawn(List.of(finding(1, Severity.NIT))).startsWith(" It is listed here:\n> - "));
        assertTrue(several.startsWith(" They are listed here:\n> - "), several);
    }

    private static Finding finding(int line, Severity severity) {
        return new Finding("src/TEST-A.java", new LineRange(line, line), severity, "TEST message", null);
    }
}
