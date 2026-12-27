package dev.codespire.workspace;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConflictMarksTest {
    private static final String TIP = "a".repeat(40);
    private static final String END = ">>>>>>> spire-base-" + TIP;

    @Test
    void countsEachMarkLineOnceWithEitherLineEnding() throws IOException {
        assertEquals(new ConflictMarks(1, 1, 1), marks("one\n<<<<<<< HEAD\nours\n=======\ntheirs\n" + END));
        assertEquals(new ConflictMarks(1, 1, 1), marks("one\r\n<<<<<<< HEAD\r\nours\r\n=======\r\ntheirs\r\n" + END + "\r\n"));
    }

    @Test
    void textThatOnlyLooksLikeAMarkIsNone() throws IOException {
        assertEquals(ConflictMarks.NONE, marks("<<<<<<< HEAD~1\n========\n =======\n>>>>>>> TEST-branch\n>>>>>>> spire-base-"
                + "b".repeat(40) + "\nsay " + END + "\n"));
        assertEquals(ConflictMarks.NONE, marks(""));
    }

    /** Past the size JGit merges as text, and far past what the file may take of a small heap. */
    @Test
    void aMarkBehindFiftyMebibytesIsFound() throws IOException {
        byte[] mebibyte = "TEST line of text\n".repeat(60_000).getBytes(StandardCharsets.UTF_8);
        List<InputStream> parts = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            parts.add(new ByteArrayInputStream(mebibyte));
        }
        parts.add(new ByteArrayInputStream((END + "\n").getBytes(StandardCharsets.UTF_8)));

        try (InputStream content = new SequenceInputStream(Collections.enumeration(parts))) {
            assertEquals(new ConflictMarks(0, 0, 1), ConflictMarks.in(content, TIP));
        }
    }

    /** Two names must never read alike, and one name never as two lines. */
    @Test
    void aListedPathIsAJsonString() {
        assertEquals("\"app/[id]/page.tsx\"", BaseMerge.quoted("app/[id]/page.tsx"));
        assertEquals("\"a\\u000ab\\u0009\"", BaseMerge.quoted("a\nb\t"));
        assertEquals("\"a\\\"b\\\\c\"", BaseMerge.quoted("a\"b\\c"));
    }

    private static ConflictMarks marks(String content) throws IOException {
        return ConflictMarks.in(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), TIP);
    }
}
