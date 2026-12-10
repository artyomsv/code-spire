package dev.codespire.worker.pipeline;

import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The changed new-side lines of a diff (moved from NewFindingScopeTest). */
class DeltaLinesTest {

    /** src/A.java: line 11 added, line 12 a context line; a removal before new line 20. */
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
            """;

    @Test
    void aFileOnlyInTheCompareIsNotDelta() {
        assertEquals(Map.of("a.md", Set.of(3)), DeltaLines.intersect(
                Map.of("a.md", Set.of(3), "merged.md", Set.of(1)), Map.of("a.md", Set.of(3, 9))));
    }

    @Test
    void linesMergedIntoAPullRequestFileAreNotDelta() {
        assertEquals(Map.of("a.md", Set.of(3)), DeltaLines.intersect(Map.of("a.md", Set.of(3, 40)),
                Map.of("a.md", Set.of(3))));
    }

    @Test
    void aFileWithNoCommonLineStaysEmpty() {
        assertEquals(Map.of("a.md", Set.of()), DeltaLines.intersect(Map.of("a.md", Set.of(40)),
                Map.of("a.md", Set.of(3))));
    }

    /** Review of PR #531: a pull request patch the forge left out has no lines, which says nothing changed nowhere. */
    @Test
    void anEmptyPullRequestFileKeepsTheCompare() {
        assertEquals(Map.of("big.java", Set.of(7)), DeltaLines.intersect(Map.of("big.java", Set.of(7)),
                Map.of("big.java", Set.of())));
    }

    @Test
    void wholeFileOnOneSideTakesTheOther() {
        assertEquals(Map.of("a.bin", Set.of(5)), DeltaLines.intersect(Map.of("a.bin", DeltaLines.WHOLE_FILE),
                Map.of("a.bin", Set.of(5))));
        assertEquals(Map.of("a.bin", Set.of(5)), DeltaLines.intersect(Map.of("a.bin", Set.of(5)),
                Map.of("a.bin", DeltaLines.WHOLE_FILE)));
    }

    @Test
    void wholeFileOnBothSidesStaysWhole() {
        assertSame(DeltaLines.WHOLE_FILE, DeltaLines.intersect(Map.of("a.bin", DeltaLines.WHOLE_FILE),
                Map.of("a.bin", DeltaLines.WHOLE_FILE)).get("a.bin"));
    }

    @Test
    void contextLinesAreNotChanges() {
        Set<Integer> lines = DeltaLines.changedNewLines(UnifiedDiffParser.parse(COMPARE)).get("src/A.java");
        assertTrue(lines.contains(11));
        assertTrue(lines.contains(20));
        assertFalse(lines.contains(10));
        assertFalse(lines.contains(12));
    }
}
