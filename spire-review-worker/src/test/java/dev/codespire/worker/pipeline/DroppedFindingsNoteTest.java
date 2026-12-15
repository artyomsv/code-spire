package dev.codespire.worker.pipeline;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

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
}
