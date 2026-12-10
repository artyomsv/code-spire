package dev.codespire.worker.pipeline;

import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void contextLinesAreNotChanges() {
        Set<Integer> lines = DeltaLines.changedNewLines(UnifiedDiffParser.parse(COMPARE)).get("src/A.java");
        assertTrue(lines.contains(11));
        assertTrue(lines.contains(20));
        assertFalse(lines.contains(10));
        assertFalse(lines.contains(12));
    }
}
