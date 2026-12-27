package dev.codespire.encryption;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeptWorkCipherTest {

    private static final String RUN = "TEST-run-1";

    private static final long LIMIT = 8L * 1024 * 1024;

    private final String key = KeptWorkCipher.newKey();

    /** Longer than one segment, so the segments are tested too. */
    private final byte[] content = random(3 * 1024 * 1024 + 7);

    @Test
    void whatIsSealedOpensAgain() throws IOException {
        byte[] sealed = seal(content);

        assertFalse(Arrays.equals(content, sealed));
        assertArrayEquals(content, open(key, RUN, sealed));
        assertTrue(sealed.length <= KeptWorkCipher.sealedLimit(content.length), "the limit covers the encrypted size");
    }

    @Test
    void aChangedByteIsRefused() throws IOException {
        byte[] sealed = seal(content);
        sealed[sealed.length - 20] ^= 1;

        assertThrows(IOException.class, () -> open(key, RUN, sealed));
    }

    /** Cut where a segment ends, so every segment that is left is whole. */
    @Test
    void aMissingEndIsRefused() throws IOException {
        byte[] sealed = Arrays.copyOf(seal(content), 2 * 1024 * 1024);

        assertThrows(IOException.class, () -> open(key, RUN, sealed));
    }

    @Test
    void anotherKeyIsRefused() throws IOException {
        byte[] sealed = seal(content);

        assertThrows(IOException.class, () -> open(KeptWorkCipher.newKey(), RUN, sealed));
    }

    @Test
    void theWorkOfAnotherRunIsRefused() throws IOException {
        byte[] sealed = seal(content);

        assertThrows(IOException.class, () -> open(key, "TEST-run-2", sealed));
    }

    @Test
    void moreContentThanAllowedIsRefused() throws IOException {
        byte[] sealed = seal(content);
        ByteArrayOutputStream opened = new ByteArrayOutputStream();

        assertThrows(IOException.class, () -> new KeptWorkCipher(key, RUN)
                .open(new ByteArrayInputStream(sealed), opened, content.length - 1));
        new KeptWorkCipher(key, RUN).open(new ByteArrayInputStream(sealed), new ByteArrayOutputStream(), content.length);
    }

    @Test
    void everyKeyIsNewAndAWrongOneIsNotQuoted() {
        assertNotEquals(key, KeptWorkCipher.newKey());
        String notAKey = EncryptionService.generateKeysetBase64();

        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> new KeptWorkCipher(notAKey, RUN));

        assertFalse(refused.getMessage().contains(notAKey));
        assertTrue(refused.getCause() == null, "the cause could quote the key");
        assertThrows(IllegalArgumentException.class, () -> new KeptWorkCipher(key, " "));
    }

    private byte[] seal(byte[] plain) throws IOException {
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        new KeptWorkCipher(key, RUN).seal(new ByteArrayInputStream(plain), sealed);
        return sealed.toByteArray();
    }

    private static byte[] open(String key, String run, byte[] sealed) throws IOException {
        ByteArrayOutputStream opened = new ByteArrayOutputStream();
        new KeptWorkCipher(key, run).open(new ByteArrayInputStream(sealed), opened, LIMIT);
        return opened.toByteArray();
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        new Random(674).nextBytes(bytes);
        return bytes;
    }
}
