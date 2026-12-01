package dev.codespire.secrets;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The envelope a sign-in pod's courier prints and the run worker opens in memory. */
class SealedEnvelopeTest {

    /** One key pair for the class: RSA 3072 generation is slow, and no test changes it. */
    private static final KeyPair KEYS = SealedEnvelope.newKeyPair();

    private static final String MARKER = "TEST-credential-marker";

    private static final byte[] PLAIN = ("{\"tokens\":\"" + MARKER + "\"}").getBytes(StandardCharsets.UTF_8);

    private static String sealed() {
        return SealedEnvelope.seal(PLAIN, KEYS.getPublic());
    }

    /** The parts after the prefix: wrapped key, iv, ciphertext. */
    private static String[] parts(String line) {
        return line.substring(SealedEnvelope.PREFIX.length()).split(":", -1);
    }

    private static SealedEnvelope.Refusal refusal(String line) {
        return SealedEnvelope.unseal(line, KEYS.getPrivate()).refusal().orElseThrow();
    }

    /** Flips one character in the middle of a part: a middle base64 character carries six whole bits. */
    private static String flipped(String line, int part) {
        String[] parts = parts(line);
        char[] chars = parts[part].toCharArray();
        int middle = chars.length / 2;
        chars[middle] = chars[middle] == 'A' ? 'B' : 'A';
        parts[part] = new String(chars);
        return SealedEnvelope.PREFIX + String.join(":", parts);
    }

    @Test
    void whatIsSealedOpensWithTheMatchingKey() {
        Optional<byte[]> opened = SealedEnvelope.open(sealed(), KEYS.getPrivate());

        assertArrayEquals(PLAIN, opened.orElseThrow());
    }

    @Test
    void anotherKeyOpensNothing() {
        KeyPair other = SealedEnvelope.newKeyPair();

        assertEquals(Optional.empty(), SealedEnvelope.open(sealed(), other.getPrivate()));
        assertEquals(SealedEnvelope.Refusal.KEY_REFUSED,
                SealedEnvelope.unseal(sealed(), other.getPrivate()).refusal().orElseThrow());
    }

    @Test
    void aChangedCiphertextOpensNothing() {
        String changed = flipped(sealed(), 2);

        assertEquals(Optional.empty(), SealedEnvelope.open(changed, KEYS.getPrivate()));
        assertEquals(SealedEnvelope.Refusal.CHECK_FAILED, refusal(changed));
    }

    @Test
    void aChangedWrappedKeyOpensNothing() {
        assertEquals(SealedEnvelope.Refusal.KEY_REFUSED, refusal(flipped(sealed(), 0)));
    }

    @Test
    void aTruncatedEnvelopeOpensNothing() {
        String line = sealed();
        // Four base64 characters are one whole quantum: what is left still decodes, and the tag is cut.
        String cutCiphertext = line.substring(0, line.length() - 4);
        String cutParts = line.substring(0, line.lastIndexOf(':'));

        assertEquals(SealedEnvelope.Refusal.CHECK_FAILED, refusal(cutCiphertext));
        assertEquals(SealedEnvelope.Refusal.MALFORMED, refusal(cutParts));
        assertEquals(SealedEnvelope.Refusal.MALFORMED, refusal(SealedEnvelope.PREFIX));
        assertEquals(Optional.empty(), SealedEnvelope.open(cutCiphertext, KEYS.getPrivate()));
    }

    @Test
    void twoSealsOfTheSameBytesDiffer() {
        String[] first = parts(sealed());
        String[] second = parts(sealed());

        assertNotEquals(first[0], second[0], "a fresh content key each time");
        assertNotEquals(first[1], second[1], "a fresh iv each time");
        assertNotEquals(first[2], second[2]);
    }

    @Test
    void theLineOfTheLargestPlainIsUnderSixtyFourKibibytes() {
        String line = SealedEnvelope.seal(new byte[SealedEnvelope.MAX_PLAIN_BYTES], KEYS.getPublic());

        assertTrue(line.length() < 64 * 1024, "line of " + line.length() + " characters");
        assertEquals(SealedEnvelope.MAX_PLAIN_BYTES, SealedEnvelope.open(line, KEYS.getPrivate()).orElseThrow().length);
    }

    @Test
    void aPlainOverTheBoundIsRefused() {
        byte[] over = new byte[SealedEnvelope.MAX_PLAIN_BYTES + 1];

        assertThrows(IllegalArgumentException.class, () -> SealedEnvelope.seal(over, KEYS.getPublic()));
    }

    @Test
    void noneAndAForeignLineOpenNothing() {
        assertEquals(Optional.empty(), SealedEnvelope.open(SealedEnvelope.NONE, KEYS.getPrivate()));
        assertEquals(Optional.empty(), SealedEnvelope.open("TEST-not-an-envelope", KEYS.getPrivate()));
        assertEquals(Optional.empty(), SealedEnvelope.open(null, KEYS.getPrivate()));
        assertEquals(SealedEnvelope.Refusal.NONE, refusal(SealedEnvelope.NONE));
        assertEquals(SealedEnvelope.Refusal.NOT_SEALED, refusal("TEST-not-an-envelope"));
        assertEquals(SealedEnvelope.Refusal.MALFORMED, refusal(SealedEnvelope.PREFIX + "!!:!!:!!"));
    }

    @Test
    void theLineNeverContainsThePlainText() {
        String line = SealedEnvelope.seal(MARKER.getBytes(StandardCharsets.UTF_8), KEYS.getPublic());

        assertFalse(line.contains(MARKER), line);
        assertTrue(line.startsWith(SealedEnvelope.PREFIX));
    }

    @Test
    void noOpeningTextOrRefusalTextCarriesThePlainText() {
        SealedEnvelope.Opening opened = SealedEnvelope.unseal(sealed(), KEYS.getPrivate());
        SealedEnvelope.Opening refused = SealedEnvelope.unseal(flipped(sealed(), 2), KEYS.getPrivate());
        IllegalArgumentException over = assertThrows(IllegalArgumentException.class,
                () -> SealedEnvelope.seal(overBoundWithMarker(), KEYS.getPublic()));

        assertFalse(opened.toString().contains(MARKER), opened.toString());
        assertFalse(refused.toString().contains(MARKER), refused.toString());
        assertFalse(over.getMessage().contains(MARKER), over.getMessage());
    }

    private static byte[] overBoundWithMarker() {
        byte[] over = new byte[SealedEnvelope.MAX_PLAIN_BYTES + 1];
        byte[] marker = MARKER.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(marker, 0, over, 0, marker.length);
        return over;
    }

    @Test
    void thePublicKeyTokenHasNoSpaceAndRoundTrips() {
        String token = SealedEnvelope.encodePublicKey(KEYS.getPublic());
        PublicKey decoded = SealedEnvelope.decodePublicKey(token);

        assertFalse(token.chars().anyMatch(Character::isWhitespace), token);
        assertArrayEquals(KEYS.getPublic().getEncoded(), decoded.getEncoded());
        String line = SealedEnvelope.seal(PLAIN, decoded);
        assertArrayEquals(PLAIN, SealedEnvelope.open(line, KEYS.getPrivate()).orElseThrow());
    }

    @Test
    void aTokenThatIsNoKeyIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> SealedEnvelope.decodePublicKey("TEST-not-a-key"));
    }
}
