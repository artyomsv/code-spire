package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The re-review scope bound (review quality increment 3, design §3): which new findings a later round may post. */
class NewFindingScopeTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";

    /** src/A.java: line 11 added, line 12 a context line; a removal before new line 20; src/B.java renamed only. */
    private static final String COMPARE = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -10,3 +10,4 @@
             ten
            +eleven
             twelve
             thirteen
            @@ -18,3 +19,2 @@
             nineteen
            -gone
             twenty
            diff --git a/src/Old.java b/src/B.java
            similarity index 100%
            rename from src/Old.java
            rename to src/B.java
            """;

    private static Finding finding(String path, int line, Severity severity) {
        return new Finding(path, new LineRange(line, line), severity, "TEST message", null);
    }

    private static ReviewResult result(Finding... findings) {
        return new ReviewResult(List.of(findings), "TEST summary", ModelUsage.of("m", 1, 1));
    }

    private static InterHeadDiff changed() {
        return new InterHeadDiff.Changed(PRIOR, NewFindingScope.changedNewLines(UnifiedDiffParser.parse(COMPARE)));
    }

    @Test
    void aFirstReviewIsUntouched() {
        ReviewResult first = result(finding("src/A.java", 12, Severity.NIT));
        assertSame(first, NewFindingScope.bound(first, new InterHeadDiff.NotBounded()));
    }

    @Test
    void aFindingOnAnAddedLineIsKept() {
        ReviewResult bounded = NewFindingScope.bound(result(finding("src/A.java", 11, Severity.MINOR)), changed());
        assertEquals(1, bounded.findings().size());
        assertEquals("TEST summary", bounded.summary(), "nothing dropped, nothing said");
    }

    @Test
    void aFindingOnAnUnchangedLineOfAChangedFileIsDroppedAndCounted() {
        ReviewResult bounded = NewFindingScope.bound(result(finding("src/A.java", 12, Severity.MINOR),
                finding("src/A.java", 11, Severity.INFO)), changed());

        assertEquals(List.of(11), bounded.findings().stream().map(f -> f.range().startLine()).toList());
        assertTrue(bounded.summary().contains("1 new finding below Major was not posted"), bounded.summary());
        assertTrue(bounded.summary().contains("`1111111`"), bounded.summary());
    }

    /** A dropped finding is named in the summary, so the author can fix it in the same round (operator feedback). */
    @Test
    void aDroppedFindingIsListedWithItsPlaceSeverityAndMessage() {
        ReviewResult bounded = NewFindingScope.bound(result(new Finding("src/A.java", new LineRange(12, 12),
                Severity.MINOR, "TEST the header\n  is   ignored", null)), changed());

        assertTrue(bounded.summary().contains("It does not block"), bounded.summary());
        assertTrue(bounded.summary().contains("\n> - `src/A.java:12` (Minor): TEST the header is   ignored"),
                bounded.summary());
    }

    /** A summary near the forge's body limit gets the count alone, so the list never makes a review fail to post. */
    @Test
    void aLongSummaryGetsTheCountAlone() {
        ReviewResult longSummary = new ReviewResult(List.of(finding("src/A.java", 12, Severity.MINOR)),
                "TEST " + "s".repeat(59_990), ModelUsage.of("m", 1, 1));

        String summary = NewFindingScope.bound(longSummary, changed()).summary();

        assertTrue(summary.contains("1 new finding below Major was not posted"), summary);
        assertFalse(summary.contains("listed here"), summary);
        assertFalse(summary.contains("> - `src/A.java:12`"), summary);
    }

    /** The excerpt is built in one pass that stops at the cut: a huge run of spaces costs no more than the output. */
    @Test
    void aHugeRunOfSpacesIsCutQuickly() {
        String message = "a" + " ".repeat(500_000) + "b";

        String shown = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> NewFindingScope.oneLine(message));

        // Only the first 4,000 characters are read; their trailing blanks say nothing, so the excerpt is "a" and a cut.
        assertEquals("a…", shown);
    }

    /** Every line break moves the cursor on, NEL (U+0085) included, which Character.isWhitespace does not name. */
    @Test
    void aNextLineCharacterEndsAndDoesNotHang() {
        String shown = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> NewFindingScope.oneLine("a\u0085b c\r\n  d"));

        assertEquals("a b c d", shown);
    }

    /** An emoji across the 4,000-unit input limit is dropped whole, never half of it. */
    @Test
    void theInputCutNeverSplitsACharacter() {
        String message = "a\n" + " ".repeat(3_997) + "😀";

        assertEquals("a…", NewFindingScope.oneLine(message));
    }

    /** Blanks before a line break are dropped before they are counted, so they never push text past the cut. */
    @Test
    void blanksBeforeALineBreakDoNotCountTowardTheCut() {
        assertEquals("a b", NewFindingScope.oneLine("a" + " ".repeat(199) + "\nb"));
    }

    /** Only line breaks are flattened: a quoted input keeps its spaces, so the author can reproduce it. */
    @Test
    void spacesInsideALineAreKept() {
        ReviewResult bounded = NewFindingScope.bound(result(new Finding("src/A.java", new LineRange(12, 12),
                Severity.MINOR, "TEST the parser rejects `a  b`\n\nbut accepts `a b`", null)), changed());

        assertTrue(bounded.summary().contains("TEST the parser rejects `a  b` but accepts `a b`"), bounded.summary());
    }

    @Test
    void aLongDroppedMessageIsCut() {
        String message = "TEST " + "x".repeat(400);
        ReviewResult bounded = NewFindingScope.bound(result(new Finding("src/A.java", new LineRange(12, 12),
                Severity.MINOR, message, null)), changed());

        assertFalse(bounded.summary().contains(message), bounded.summary());
        assertTrue(bounded.summary().contains("TEST " + "x".repeat(195) + "…"), bounded.summary());
    }

    /** The cut counts characters, not UTF-16 units: an emoji at the edge is kept whole or not at all. */
    @Test
    void theCutNeverSplitsACharacter() {
        String emoji = "😀";
        ReviewResult bounded = NewFindingScope.bound(result(new Finding("src/A.java", new LineRange(12, 12),
                Severity.MINOR, "x".repeat(199) + emoji + "tail", null)), changed());

        assertTrue(bounded.summary().contains("x".repeat(199) + emoji + "…"), bounded.summary());
    }

    /** A line break in a model-supplied path is written out, so no line of the path starts a line of the note. */
    @Test
    void aPathWithALineBreakStaysOnItsLine() {
        String path = "src/A.java\n/close";
        InterHeadDiff diff = new InterHeadDiff.Changed(PRIOR, Map.of(path, Set.of(1)));
        ReviewResult bounded = NewFindingScope.bound(result(finding(path, 12, Severity.MINOR)), diff);

        assertFalse(bounded.summary().contains("\n/close"), bounded.summary());
        assertTrue(bounded.summary().contains("> - `src/A.java\\n/close:12` (Minor)"), bounded.summary());
    }

    /** A real tab and a literal backslash-t must not show as the same file. */
    @Test
    void aLiteralBackslashIsEscapedToo() {
        assertEquals("a\\tb", NewFindingScope.visible("a\tb"));
        assertEquals("a\\\\tb", NewFindingScope.visible("a\\tb"));
    }

    /** The path is cut too, keeping its end, so the file name stays visible and the note stays bounded. */
    @Test
    void aLongPathIsCutFromItsStart() {
        String shown = NewFindingScope.visible("d/".repeat(300) + "TestA.java");

        assertEquals("…" + "d/".repeat(95) + "TestA.java", shown);
    }

    @Test
    void aPathWithABacktickIsShownAsIs() {
        assertEquals("``a`b.java:3``", NewFindingScope.codeSpan("a`b.java:3"));
        assertEquals("`` `a.java ``", NewFindingScope.codeSpan("`a.java"));
    }

    @Test
    void theListStopsAtItsCapAndCountsTheRest() {
        Finding[] dropped = new Finding[12];
        for (int i = 0; i < dropped.length; i++) {
            dropped[i] = finding("src/A.java", 12, Severity.NIT);
        }
        ReviewResult bounded = NewFindingScope.bound(result(dropped), changed());

        long listed = bounded.summary().lines().filter(l -> l.startsWith("> - `src/A.java:12`")).count();
        assertEquals(10, listed, bounded.summary());
        assertTrue(bounded.summary().contains("> - and 2 more"), bounded.summary());
    }

    @Test
    void majorAndAboveMayBeNewAnywhere() {
        ReviewResult bounded = NewFindingScope.bound(result(finding("src/Untouched.java", 5, Severity.MAJOR),
                finding("src/Untouched.java", 6, Severity.BLOCKER)), changed());
        assertEquals(2, bounded.findings().size());
    }

    @Test
    void aRangeThatTouchesAnAddedLineIsKept() {
        Finding wide = new Finding("src/A.java", new LineRange(9, 11), Severity.MINOR, "TEST message", null);
        assertEquals(1, NewFindingScope.bound(result(wide), changed()).findings().size());
    }

    @Test
    void theLineWhereARemovalHappenedIsInScope() {
        assertEquals(1, NewFindingScope.bound(result(finding("src/A.java", 20, Severity.MINOR)), changed())
                .findings().size());
        assertEquals(0, NewFindingScope.bound(result(finding("src/A.java", 19, Severity.MINOR)), changed())
                .findings().size(), "the context line before the removal did not change");
    }

    @Test
    void aPureRenameKeepsOnlyMajorAndAboveUnderItsNewPath() {
        ReviewResult bounded = NewFindingScope.bound(result(finding("src/B.java", 3, Severity.MINOR),
                finding("src/B.java", 4, Severity.MAJOR)), changed());
        assertEquals(List.of(Severity.MAJOR), bounded.findings().stream().map(Finding::severity).toList());
    }

    @Test
    void aBinaryFileIsWhollyInScope() {
        Map<String, Set<Integer>> lines = NewFindingScope.changedNewLines(UnifiedDiffParser.parse("""
                diff --git a/img/logo.png b/img/logo.png
                Binary files a/img/logo.png and b/img/logo.png differ
                """));
        ReviewResult bounded = NewFindingScope.bound(result(finding("img/logo.png", 900, Severity.NIT)),
                new InterHeadDiff.Changed(PRIOR, lines));
        assertEquals(1, bounded.findings().size());
    }

    /** A model-supplied range is not capped by the parser: the check must not walk it line by line. */
    @Test
    void aHugeRangeIsCheckedAgainstTheChangedLinesOnly() {
        Finding huge = new Finding("src/B.java", new LineRange(1, Integer.MAX_VALUE), Severity.MINOR, "TEST message",
                null);
        Finding hugeOnAChange = new Finding("src/A.java", new LineRange(1, Integer.MAX_VALUE), Severity.MINOR,
                "TEST message", null);
        ReviewResult bounded = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> NewFindingScope.bound(result(huge, hugeOnAChange), changed()));
        assertEquals(List.of("src/A.java"), bounded.findings().stream().map(Finding::path).toList());
    }

    @Test
    void theSameHeadAgainKeepsOnlyMajorAndAbove() {
        ReviewResult bounded = NewFindingScope.bound(result(finding("src/A.java", 11, Severity.MINOR),
                finding("src/A.java", 11, Severity.MAJOR), finding("src/A.java", 12, Severity.NIT)),
                new InterHeadDiff.SameHead(PRIOR));

        assertEquals(List.of(Severity.MAJOR), bounded.findings().stream().map(Finding::severity).toList());
        assertTrue(bounded.summary().contains("2 new findings below Major were not posted: this head was reviewed "
                + "before"), bounded.summary());
    }

    @Test
    void anUnreachablePriorHeadKeepsEverythingAndSaysSo() {
        ReviewResult bounded = NewFindingScope.bound(result(finding("src/A.java", 12, Severity.NIT)),
                new InterHeadDiff.Unreachable(PRIOR));

        assertEquals(1, bounded.findings().size());
        assertTrue(bounded.summary().contains("could not be compared"), bounded.summary());
    }

    @Test
    void anUnreachablePriorHeadSaysNothingWhenNoFindingCouldHaveBeenDropped() {
        ReviewResult majorOnly = result(finding("src/A.java", 12, Severity.MAJOR));
        assertSame(majorOnly, NewFindingScope.bound(majorOnly, new InterHeadDiff.Unreachable(PRIOR)));
    }

    @Test
    void aDegradedResultIsUntouched() {
        ReviewResult degraded = ReviewResult.degraded("TEST degraded", ModelUsage.of("m", 1, 1));
        assertSame(degraded, NewFindingScope.bound(degraded, new InterHeadDiff.SameHead(PRIOR)));
    }

    @Test
    void contextLinesAreNotChanges() {
        Set<Integer> lines = NewFindingScope.changedNewLines(UnifiedDiffParser.parse(COMPARE)).get("src/A.java");
        assertTrue(lines.contains(11));
        assertTrue(lines.contains(20));
        assertFalse(lines.contains(10));
        assertFalse(lines.contains(12));
    }
}
