package dev.codespire.scm.github;

import dev.codespire.contract.scm.LogTail;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is kept of a body, and what is said of its size and its end. */
class BodyTailTest {

    @Test
    void aCutCharacterIsDropped() throws Exception {
        byte[] body = ("ab" + "é".repeat(10)).getBytes(StandardCharsets.UTF_8);

        // é is two bytes: a five-byte tail starts inside one, and that half is dropped.
        LogTail tail = BodyTail.of(new ByteArrayInputStream(body), 5, Long.MAX_VALUE);
        assertEquals("éé", tail.text());
        assertTrue(tail.reachedEnd());
    }

    /**
     * Past the read cap the tail is of what was read, and it says so: the text after the cap is never in it (review of
     * PR #493, code-quality M-2).
     */
    @Test
    void aBodyPastTheReadCapIsNotItsEnd() throws Exception {
        byte[] body = "0123456789TEST-AFTER-THE-CAP".getBytes(StandardCharsets.UTF_8);

        LogTail tail = BodyTail.of(new ByteArrayInputStream(body), 4, 10);

        assertEquals("6789", tail.text());
        assertFalse(tail.reachedEnd());
        assertNull(tail.totalBytes(), "what was read is not the size of the whole");
    }

    @Test
    void aBodyExactlyAtTheReadCapReachedItsEnd() throws Exception {
        LogTail tail = BodyTail.of(new ByteArrayInputStream(
                "0123456789".getBytes(StandardCharsets.UTF_8)), 4, 10);

        assertEquals("6789", tail.text());
        assertTrue(tail.reachedEnd());
        assertEquals(10L, tail.totalBytes());
    }
}
