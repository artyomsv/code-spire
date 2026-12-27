package dev.codespire.encryption;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.RegistryConfiguration;
import com.google.crypto.tink.StreamingAead;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters;
import com.google.crypto.tink.streamingaead.StreamingAeadConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

/**
 * Encrypts the work of one finished build before it leaves the installation, with a key that belongs to that build only
 * ({@code AES256_GCM_HKDF_1MB}). The run id is the associated data, so the work of one run never opens as that of another.
 *
 * <p>No failure holds the key or a part of the content.
 */
public final class KeptWorkCipher {

    /** The encrypted form is longer: a header and one tag for each segment. */
    private static final int SEGMENT_BYTES = 1024 * 1024;

    private static final int TAG_BYTES = 16;

    private static final int HEADER_BYTES = 40;

    private static final int BUFFER_BYTES = 64 * 1024;

    static {
        try {
            StreamingAeadConfig.register();
        } catch (GeneralSecurityException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final StreamingAead aead;

    private final byte[] runId;

    /**
     * @param key   what {@link #newKey} gave
     * @param runId the run whose work it is
     * @throws IllegalArgumentException when the key is no such key, or the run id is empty
     */
    public KeptWorkCipher(String key, String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("a run id is required: it binds the content to its run");
        }
        this.runId = runId.getBytes(StandardCharsets.UTF_8);
        this.aead = opened(key);
    }

    /** A new random key: a Tink keyset in base64. */
    public static String newKey() {
        try {
            KeysetHandle handle = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB);
            String json = TinkJsonProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get());
            return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("a key for a finished build could not be made");
        }
    }

    /** The most bytes that {@code contentBytes} can take when they are encrypted. */
    public static long sealedLimit(long contentBytes) {
        long segments = contentBytes / (SEGMENT_BYTES - TAG_BYTES) + 2;
        return contentBytes + segments * TAG_BYTES + HEADER_BYTES;
    }

    /** Encrypts all of {@code content} and closes {@code sealed}. */
    public void seal(InputStream content, OutputStream sealed) throws IOException {
        try (OutputStream out = aead.newEncryptingStream(sealed, runId)) {
            content.transferTo(out);
        } catch (GeneralSecurityException failure) {
            throw new IOException("the finished build could not be encrypted");
        }
    }

    /**
     * Decrypts all of {@code sealed}. What was written before a failure is not trusted: the caller must drop it.
     *
     * @param maxBytes more content than this is refused while it is read
     * @throws IOException when a byte was changed or is missing, or the key or the run is another one
     */
    public void open(InputStream sealed, OutputStream content, long maxBytes) throws IOException {
        try (InputStream in = aead.newDecryptingStream(sealed, runId)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            long written = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                written += read;
                if (written > maxBytes) {
                    throw new IOException("the content is longer than allowed");
                }
                content.write(buffer, 0, read);
            }
        } catch (GeneralSecurityException failure) {
            throw new IOException("the finished build could not be decrypted");
        }
    }

    private static StreamingAead opened(String key) {
        try {
            String json = new String(Base64.getDecoder().decode(key), StandardCharsets.UTF_8);
            KeysetHandle handle = TinkJsonProtoKeysetFormat.parseKeyset(json, InsecureSecretKeyAccess.get());
            return handle.getPrimitive(RegistryConfiguration.get(), StreamingAead.class);
        } catch (GeneralSecurityException | RuntimeException unusable) {
            // Not chained: the text of a parser can hold a part of what it read.
            throw new IllegalArgumentException("the key of the finished build cannot be used");
        }
    }
}
