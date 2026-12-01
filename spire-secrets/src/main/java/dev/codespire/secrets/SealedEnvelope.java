package dev.codespire.secrets;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * One line of ciphertext that only the holder of a one-time private key can open: how a sign-in pod hands its result
 * file to the run worker through a log line (M5 slice 5). The courier seals; the worker opens, in memory.
 *
 * <p>Format: {@code spire-sealed:v1:} base64(RSA-OAEP SHA-256 wrapped AES-256 key) {@code :} base64(12-byte iv)
 * {@code :} base64(AES-GCM ciphertext and tag). A fresh AES key and iv for every seal. The version prefix is also the
 * GCM associated data, so a line cannot be relabelled.
 *
 * <p>No message, exception or {@code toString} here carries plain text: a refusal is a named {@link Refusal}.
 */
public final class SealedEnvelope {

    public static final String PREFIX = "spire-sealed:v1:";

    /** The unit wrote nothing usable. */
    public static final String NONE = "spire-sealed:none";

    /** The line stays under the Kubernetes arm's 64 KiB line cap. */
    public static final int MAX_PLAIN_BYTES = 32 * 1024;

    /** Why a line opened nothing. */
    public enum Refusal {
        /** The courier's own marker: the unit wrote nothing usable. */
        NONE,
        /** Not an envelope at all. */
        NOT_SEALED,
        /** The envelope's parts are missing, extra or not base64. */
        MALFORMED,
        /** The private key did not unwrap the content key: another key, or a changed wrapped key. */
        KEY_REFUSED,
        /** The GCM tag did not match: a changed, cut or relabelled ciphertext. */
        CHECK_FAILED
    }

    private static final String RSA = "RSA";

    private static final int RSA_BITS = 3072;

    private static final String OAEP = "RSA/ECB/OAEPPadding";

    private static final OAEPParameterSpec OAEP_SHA256 = new OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

    private static final String GCM = "AES/GCM/NoPadding";

    private static final int AES_BITS = 256;

    private static final int IV_BYTES = 12;

    private static final int TAG_BITS = 128;

    private static final byte[] ASSOCIATED = "spire-sealed:v1".getBytes(StandardCharsets.US_ASCII);

    private static final SecureRandom RANDOM = new SecureRandom();

    private SealedEnvelope() {
    }

    public static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(RSA);
            generator.initialize(RSA_BITS, RANDOM);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA key generation is unavailable", e);
        }
    }

    /** Base64 of the X.509 form: one token with no space, safe as a command argument. */
    public static String encodePublicKey(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    public static PublicKey decodePublicKey(String encoded) {
        try {
            byte[] der = Base64.getDecoder().decode(encoded);
            return KeyFactory.getInstance(RSA).generatePublic(new X509EncodedKeySpec(der));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new IllegalArgumentException("not an encoded RSA public key");
        }
    }

    public static String seal(byte[] plain, PublicKey to) {
        if (plain.length > MAX_PLAIN_BYTES) {
            throw new IllegalArgumentException(
                    "plain text of " + plain.length + " bytes is over the bound of " + MAX_PLAIN_BYTES);
        }
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(AES_BITS, RANDOM);
            SecretKey content = generator.generateKey();
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher wrap = Cipher.getInstance(OAEP);
            wrap.init(Cipher.ENCRYPT_MODE, to, OAEP_SHA256, RANDOM);
            byte[] wrapped = wrap.doFinal(content.getEncoded());
            Cipher aes = Cipher.getInstance(GCM);
            aes.init(Cipher.ENCRYPT_MODE, content, new GCMParameterSpec(TAG_BITS, iv));
            aes.updateAAD(ASSOCIATED);
            byte[] sealed = aes.doFinal(plain);
            Base64.Encoder base64 = Base64.getEncoder();
            return PREFIX + base64.encodeToString(wrapped) + ":" + base64.encodeToString(iv) + ":"
                    + base64.encodeToString(sealed);
        } catch (GeneralSecurityException e) {
            // The cause's message is the provider's, never the plain text; still, keep only its class name.
            throw new IllegalStateException("sealing failed: " + e.getClass().getSimpleName());
        }
    }

    /** @return the plain bytes; empty for {@link #NONE}, a foreign line, or a failed check */
    public static Optional<byte[]> open(String line, PrivateKey with) {
        return unseal(line, with).plain();
    }

    /** As {@link #open}, with the reason a line opened nothing. */
    public static Opening unseal(String line, PrivateKey with) {
        if (line == null) {
            return Opening.refused(Refusal.NOT_SEALED);
        }
        if (NONE.equals(line)) {
            return Opening.refused(Refusal.NONE);
        }
        if (!line.startsWith(PREFIX)) {
            return Opening.refused(Refusal.NOT_SEALED);
        }
        Optional<Parts> parts = Parts.of(line.substring(PREFIX.length()));
        if (parts.isEmpty()) {
            return Opening.refused(Refusal.MALFORMED);
        }
        Parts envelope = parts.orElseThrow();
        Optional<SecretKey> content = unwrap(envelope.wrapped(), with);
        if (content.isEmpty()) {
            return Opening.refused(Refusal.KEY_REFUSED);
        }
        return decrypt(content.orElseThrow(), envelope.iv(), envelope.sealed());
    }

    /** The three decoded parts of an envelope; never printed, so the default record text is not a leak path. */
    private record Parts(byte[] wrapped, byte[] iv, byte[] sealed) {

        private static final int COUNT = 3;

        static Optional<Parts> of(String body) {
            String[] parts = body.split(":", -1);
            if (parts.length != COUNT) {
                return Optional.empty();
            }
            try {
                Base64.Decoder base64 = Base64.getDecoder();
                Parts decoded = new Parts(base64.decode(parts[0]), base64.decode(parts[1]), base64.decode(parts[2]));
                return decoded.iv().length == IV_BYTES ? Optional.of(decoded) : Optional.empty();
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    private static Optional<SecretKey> unwrap(byte[] wrapped, PrivateKey with) {
        try {
            Cipher unwrap = Cipher.getInstance(OAEP);
            unwrap.init(Cipher.DECRYPT_MODE, with, OAEP_SHA256);
            byte[] key = unwrap.doFinal(wrapped);
            if (key.length != AES_BITS / Byte.SIZE) {
                return Optional.empty();
            }
            return Optional.of(new SecretKeySpec(key, "AES"));
        } catch (GeneralSecurityException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Opening decrypt(SecretKey content, byte[] iv, byte[] sealed) {
        try {
            Cipher aes = Cipher.getInstance(GCM);
            aes.init(Cipher.DECRYPT_MODE, content, new GCMParameterSpec(TAG_BITS, iv));
            aes.updateAAD(ASSOCIATED);
            return Opening.opened(aes.doFinal(sealed));
        } catch (AEADBadTagException e) {
            return Opening.refused(Refusal.CHECK_FAILED);
        } catch (GeneralSecurityException | RuntimeException e) {
            return Opening.refused(Refusal.CHECK_FAILED);
        }
    }

    /** The result of {@link #unseal}: the plain bytes, or the reason there are none. Its text names no byte. */
    public static final class Opening {

        private final byte[] plain;

        private final Refusal refusal;

        private Opening(byte[] plain, Refusal refusal) {
            this.plain = plain;
            this.refusal = refusal;
        }

        static Opening opened(byte[] plain) {
            return new Opening(plain, null);
        }

        static Opening refused(Refusal refusal) {
            return new Opening(null, refusal);
        }

        /** A copy, so a caller that clears its bytes clears only its own. */
        public Optional<byte[]> plain() {
            return plain == null ? Optional.empty() : Optional.of(Arrays.copyOf(plain, plain.length));
        }

        public Optional<Refusal> refusal() {
            return Optional.ofNullable(refusal);
        }

        @Override
        public String toString() {
            return plain == null ? "Opening[refused " + refusal + "]" : "Opening[" + plain.length + " bytes]";
        }
    }
}
