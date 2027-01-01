package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DigestsTest {

    /** More than one buffer, so a false copy has begun before it is found. */
    private static final int SIZE = 200_000;

    private static final int MIB = 1024 * 1024;

    private final byte[] content = content();

    private final String digest = Digests.of(content);

    @Test
    void theNamedBytesAreCopied() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        Digests.copy(new ByteArrayInputStream(content), digest, SIZE, out, () -> true);

        assertArrayEquals(content, out.toByteArray());
    }

    @Test
    void aReceiverNeverHasAllBytesOfAFalseLayer() {
        byte[] other = content.clone();
        other[0] ^= 1;

        assertRefused(other);
    }

    @Test
    void aLayerThatIsLongerOrShorterIsRefused() {
        assertRefused(Arrays.copyOf(content, SIZE + 1));
        assertRefused(Arrays.copyOf(content, SIZE - 1));
    }

    @Test
    void theCallerIsAskedAfterEachMebibyte() {
        byte[] large = new byte[3 * MIB];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AtomicInteger questions = new AtomicInteger();

        ImageStoreException stopped = assertThrows(ImageStoreException.class,
                () -> Digests.copy(new ByteArrayInputStream(large), Digests.of(large), large.length, out,
                        () -> questions.incrementAndGet() < 2));

        assertEquals(ImageStoreFault.STOPPED, stopped.fault());
        assertEquals(2, questions.get());
        assertEquals(2 * MIB, out.size());
    }

    private void assertRefused(byte[] sent) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ImageStoreException refused = assertThrows(ImageStoreException.class,
                () -> Digests.copy(new ByteArrayInputStream(sent), digest, SIZE, out, () -> true));

        assertEquals(ImageStoreFault.BLOCK_CHANGED, refused.fault());
        assertTrue(out.size() < SIZE, "the receiver has " + out.size() + " bytes");
    }

    private static byte[] content() {
        byte[] content = new byte[SIZE];
        for (int i = 0; i < SIZE; i++) {
            content[i] = (byte) (i * 31);
        }
        return content;
    }
}
