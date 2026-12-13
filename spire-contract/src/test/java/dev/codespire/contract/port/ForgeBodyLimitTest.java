package dev.codespire.contract.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The clip every forge adapter applies to a comment body (artyomsv/code-spire#529). */
class ForgeBodyLimitTest {

    private static final String FIRST = "### Code Spire review (`abc`) <!-- code-spire-run:token -->";

    private static String lines(int count, String text) {
        return (text + "\n").repeat(count);
    }

    @Test
    void aBodyThatFitsIsUnchanged() {
        String body = FIRST + "\n\n" + lines(10, "fine");
        assertSame(body, ForgeBodyLimit.clip(body, ForgeBodyLimit.bytes(body)));
        assertNull(ForgeBodyLimit.clip(null, 10));
    }

    @Test
    void aLongBodyFitsKeepsItsFirstLineAndSaysWhatWasLeftOut() {
        String body = FIRST + "\n\n" + lines(2_000, "a line of review text");
        String clipped = ForgeBodyLimit.clip(body, 10_000);
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 10_000, "bytes " + ForgeBodyLimit.bytes(clipped));
        assertTrue(clipped.startsWith(FIRST + "\n"));
        String note = clipped.substring(clipped.lastIndexOf("\n\n> **Note:**"));
        String prefix = clipped.substring(0, clipped.length() - note.length());
        int left = ForgeBodyLimit.bytes(body) - ForgeBodyLimit.bytes(prefix);
        assertEquals("\n\n> **Note:** this comment was cut to fit the forge's size limit; " + left
                + " bytes were left out.", note);
        assertTrue(body.startsWith(prefix));
        assertTrue(prefix.endsWith("text"), "cut at a line end: " + prefix.substring(prefix.length() - 10));
    }

    @Test
    void fitClipsAsClipDoesAndKeepsABodyThatFits() {
        String body = FIRST + "\n" + lines(500, "a line");
        assertEquals(ForgeBodyLimit.clip(body, 1_000), ForgeBodyLimit.fit(body, 1_000, "o/r#1"));
        assertSame(body, ForgeBodyLimit.fit(body, 65_000, "o/r#1"));
    }

    @Test
    void aCallersOwnCapSaysSoAndNamesNoForge() {
        String clipped = ForgeBodyLimit.capped(FIRST + "\n" + lines(500, "summary"), 1_000, "summary");
        assertTrue(clipped.contains("this summary was cut to its size cap;"), clipped);
        assertFalse(clipped.contains("forge"), clipped);
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 1_000);
    }

    @Test
    void limitsAreBytesSoWideCharactersCountMore() {
        String body = FIRST + "\n" + lines(300, "日本語のレビュー");
        String clipped = ForgeBodyLimit.clip(body, 2_000);
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 2_000);
        assertTrue(clipped.length() < 2_000, "chars " + clipped.length());
    }

    @Test
    void aCutNeverSplitsASurrogatePair() {
        String body = FIRST + "\n" + "😀".repeat(5_000); // one line of emoji: no line end to move to
        String clipped = ForgeBodyLimit.clip(body, 10_000); // the line end is too far back to move to
        String prefix = clipped.substring(0, clipped.indexOf("\n\n> **Note:**"));
        assertTrue(prefix.length() > FIRST.length() + 1_000, "cut inside the emoji line");
        assertFalse(Character.isHighSurrogate(prefix.charAt(prefix.length() - 1)));
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 10_000);
    }

    @Test
    void aCutInsideAFenceDropsTheFenceSoTheNoteIsNotCode() {
        String body = FIRST + "\n\nBefore.\n\n```java\n" + lines(2_000, "int x = 1;") + "```\n";
        String clipped = ForgeBodyLimit.clip(body, 5_000);
        assertNull(ForgeBodyLimit.openFence(clipped), clipped);
        assertFalse(clipped.contains("int x"));
        assertTrue(clipped.contains("Before."));
    }

    @Test
    void aLongerFenceIsNotClosedByAShorterRunInside() {
        String body = FIRST + "\n\n````md\n```\ninner\n```\n" + lines(2_000, "still in the outer fence") + "````\n";
        String clipped = ForgeBodyLimit.clip(body, 5_000);
        assertNull(ForgeBodyLimit.openFence(clipped), clipped);
        assertFalse(clipped.contains("inner"));
    }

    @Test
    void aTildeFenceIsTrackedToo() {
        assertEquals("~~~", ForgeBodyLimit.openFence("x\n~~~\ncode\n").run());
        assertNull(ForgeBodyLimit.openFence("x\n~~~\ncode\n~~~~\n"));
        assertNull(ForgeBodyLimit.openFence("x\n``` not `a` fence\n"));
    }

    @Test
    void aFenceOpenedOnTheFirstLineIsClosedWithItsOwnRun() {
        String body = "````\n" + lines(2_000, "code");
        String clipped = ForgeBodyLimit.clip(body, 3_000);
        assertTrue(clipped.startsWith("````\n"));
        assertNull(ForgeBodyLimit.openFence(clipped.substring(0, clipped.indexOf("\n\n> **Note:**"))));
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 3_000);
    }

    @Test
    void aCrlfFenceIsTrackedAndALongRunIsCheap() {
        assertEquals("```", ForgeBodyLimit.openFence("x\r\n```java\r\ncode\r\n").run());
        assertNull(ForgeBodyLimit.openFence("x\r\n```\r\ncode\r\n```\r\n"));
        // A run the pattern cannot finish (a line separator '.' does not match): without possessive quantifiers the
        // matcher retries at every shorter run, quadratic in the run's length.
        String failingRun = "~".repeat(100_000) + "\u2028";
        long started = System.nanoTime();
        assertNull(ForgeBodyLimit.openFence("x\n" + failingRun + "\n"));
        assertTrue(System.nanoTime() - started < 2_000_000_000L, "a long run is scanned once");
    }

    @Test
    void aLineCutInTheMiddleKeepsAnOpenSpansAngleBracketsLiteralAndAClosedSpanAsWritten() {
        // One long line: the second span's closing backtick is past the cut.
        String body = FIRST + "\n" + "`List<T>` is fine, but `<i> " + "z".repeat(30_000) + "`";
        String clipped = ForgeBodyLimit.clip(body, 10_000);
        String prefix = clipped.substring(0, clipped.indexOf("\n\n> **Note:**"));
        assertTrue(prefix.startsWith(FIRST + "\n"), "the run marker line is untouched");
        assertTrue(prefix.contains("`List<T>`"), "a span that kept its close shows its code as written");
        assertTrue(prefix.contains("`&lt;i> "), "the open span's text is escaped: " + prefix.substring(0, 120));
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 10_000);
    }

    @Test
    void aSpanOpenedOnAnEarlierLineOfTheParagraphKeepsItsCode() {
        String body = FIRST + "\n\n`List\n<T>` then `<i> " + "z".repeat(30_000) + "`";
        String clipped = ForgeBodyLimit.clip(body, 10_000);
        assertTrue(clipped.contains("\n<T>` then"), "the closed span keeps its code: " + clipped.substring(0, 140));
        assertTrue(clipped.contains("`&lt;i> "), "the open span's text is escaped");
    }

    @Test
    void aLineOfManyBacktickRunsIsScannedInLinearTime() {
        StringBuilder runs = new StringBuilder(); // 600 unmatched runs of distinct lengths, about 180,000 characters
        for (int length = 1; length <= 600; length++) {
            runs.append("`".repeat(length)).append(' ');
        }
        String body = FIRST + "\n" + runs + "TEST-MARK " + "plain ".repeat(100_000);
        long started = System.nanoTime();
        String clipped = ForgeBodyLimit.clip(body, 400_000);
        assertTrue(System.nanoTime() - started < 3_000_000_000L, "linear in the line");
        assertTrue(clipped.contains("TEST-MARK plain"), "the runs and part of the plain suffix are inside the cut");
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 400_000);
    }

    @Test
    void theNoteAloneIsCutToTheLimitToo() {
        assertTrue(ForgeBodyLimit.bytes(ForgeBodyLimit.clip("x".repeat(100), 64)) <= 64);
        assertEquals("", ForgeBodyLimit.clip("x".repeat(100), 0));
    }

    @Test
    void aFirstLineLongerThanTheRoomIsCutToo() {
        String body = "x".repeat(10_000) + "\nrest";
        String clipped = ForgeBodyLimit.clip(body, 1_000);
        assertTrue(ForgeBodyLimit.bytes(clipped) <= 1_000);
        assertTrue(clipped.startsWith("xxx"));
    }
}
