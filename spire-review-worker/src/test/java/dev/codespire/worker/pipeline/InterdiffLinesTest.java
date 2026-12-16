package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The lines one file changed between two versions of the same pull request (force-push design §2, step 3). */
class InterdiffLinesTest {

    /** The pull request as it was reviewed: it adds {@code new} after {@code two}. */
    private static final FilePatch THEN = file("""
            @@ -1,3 +1,4 @@
             one
             two
            +new
             three
            """);

    static FilePatch file(String hunks) {
        return UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                """ + hunks).getFirst();
    }

    @Test
    void aRebaseThatMovedTheLinesChangesNothing() {
        FilePatch now = file("""
                @@ -2,3 +2,4 @@
                 one
                 two
                +new
                 three
                """);

        assertEquals(Set.of(), InterdiffLines.of(THEN, now));
    }

    @Test
    void anAddedLineIsChangedAndTheOldOnesAreNot() {
        FilePatch now = file("""
                @@ -1,3 +1,5 @@
                 one
                 two
                +new
                +more
                 three
                """);

        assertEquals(Set.of(4), InterdiffLines.of(THEN, now));
    }

    @Test
    void anEditedAddedLineIsAnEditNotAnUndo() {
        FilePatch now = file("""
                @@ -1,3 +1,4 @@
                 one
                 two
                +NEW
                 three
                """);

        assertEquals(Set.of(3), InterdiffLines.of(THEN, now));
    }

    @Test
    void aRemovalMarksTheLineAtItsPlace() {
        FilePatch now = file("""
                @@ -1,4 +1,4 @@
                 one
                 two
                +new
                -three
                 four
                """);

        assertEquals(Set.of(4), InterdiffLines.of(THEN, now));
    }

    /** An undo can break code nobody touched, as an ordinary push's compare outside the pull request's diff can. */
    @Test
    void anAddedLineGoneWithNothingInItsPlaceIsAnUndo() {
        FilePatch then = file("""
                @@ -1,3 +1,5 @@
                 one
                +new
                 two
                +keep
                 three
                """);
        FilePatch now = file("""
                @@ -1,3 +1,4 @@
                 one
                 two
                +keep
                 three
                """);

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(then, now));
    }

    /** Review of PR artyomsv/code-spire#580: a line added far away does not hide an undo. */
    @Test
    void aLineAddedFarAwayDoesNotHideAnUndo() {
        FilePatch then = file("""
                @@ -1,2 +1,3 @@
                 one
                +if (user == null) return;
                 two
                """);
        FilePatch now = file("""
                @@ -200,2 +200,3 @@
                 two hundred
                +log.info("TEST");
                 two hundred one
                """);

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(then, now));
    }

    /**
     * Review of PR artyomsv/code-spire#580: a rebase that added target lines between an earlier pull request line and
     * the amended one moves the amended line by the offset of the match after it, not the one before.
     */
    @Test
    void anEditAfterARebaseThatMovedLinesTakesTheOffsetOfTheMatchAfterIt() {
        FilePatch then = file("""
                @@ -1,7 +1,10 @@
                 one
                +first
                 two
                +old
                 three
                 four
                 five
                 six
                +last
                 seven
                """);
        FilePatch now = file("""
                @@ -1,12 +1,15 @@
                 one
                +first
                 two
                 t1
                 t2
                 t3
                 t4
                 t5
                +edited
                 three
                 four
                 five
                 six
                +last
                 seven
                """);

        assertEquals(Set.of(9), InterdiffLines.of(then, now));
    }

    @Test
    void aRemovalThatIsGoneRestoresATargetLine() {
        FilePatch then = file("""
                @@ -1,3 +1,2 @@
                 one
                -two
                 three
                """);
        FilePatch now = file("""
                @@ -1,3 +1,4 @@
                 one
                 two
                +x
                 three
                """);

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(then, now));
    }

    /** A moved line reads as gone in one place and added in another: the file is whole, never unchanged. */
    @Test
    void aSwapOfTwoLinesIsNeverNoChange() {
        FilePatch then = file("""
                @@ -1,2 +1,4 @@
                 one
                +a
                +b
                 two
                """);
        FilePatch now = file("""
                @@ -1,2 +1,4 @@
                 one
                +b
                +a
                 two
                """);

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(then, now));
    }

    @Test
    void aDuplicatedLineIsMatchedOnce() {
        FilePatch then = file("""
                @@ -1,2 +1,3 @@
                 one
                +}
                 two
                """);
        FilePatch now = file("""
                @@ -1,2 +1,4 @@
                 one
                +}
                +}
                 two
                """);

        assertEquals(Set.of(3), InterdiffLines.of(then, now));
    }

    @Test
    void trailingWhitespaceIsNotAChange() {
        FilePatch now = file("""
                @@ -1,3 +1,4 @@
                 one
                 two
                +new\t \s
                 three
                """);

        assertEquals(Set.of(), InterdiffLines.of(THEN, now));
    }

    @Test
    void aFileThePullRequestDidNotChangeThenIsWhole() {
        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(null, THEN));
    }

    @Test
    void aFileWithNoHunksUnderItsOwnPathIsWhole() {
        FilePatch now = new FilePatch("src/A.java", "src/A.java", THEN.change(), THEN.language(), false, false,
                java.util.List.of());

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(THEN, now));
    }

    @Test
    void aTooLargeFileIsWhole() {
        FilePatch now = new FilePatch("src/A.java", "src/A.java", THEN.change(), THEN.language(), false, true,
                THEN.hunks());

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(THEN, now));
    }

    @Test
    void aFileWithMoreChangedLinesThanTheMatchTakesIsWhole() {
        StringBuilder hunk = new StringBuilder("@@ -1,1 +1," + (InterdiffLines.MAX_LINES + 2) + " @@\n one\n");
        for (int i = 0; i <= InterdiffLines.MAX_LINES; i++) {
            hunk.append("+line ").append(i).append('\n');
        }
        FilePatch big = file(hunk.toString());

        assertSame(DeltaLines.WHOLE_FILE, InterdiffLines.of(big, big));
    }
}
