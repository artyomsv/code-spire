package dev.codespire.imagestore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Names bytes by their sha256, and refuses bytes that are not the ones a digest names. */
final class Digests {

    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    private static final int BUFFER = 64 * 1024;

    /** The question may cost the caller a read of its database, so it is not asked for each buffer. */
    private static final int BYTES_FOR_A_QUESTION = 1024 * 1024;

    private Digests() {
    }

    static boolean isDigest(String text) {
        return DIGEST.matcher(text).matches();
    }

    static String of(byte[] content) {
        return name(sha256().digest(content));
    }

    static byte[] require(byte[] content, String digest) {
        if (!of(content).equals(digest)) {
            throw new ImageStoreException(ImageStoreFault.BLOCK_CHANGED);
        }
        return content;
    }

    /**
     * Copies exactly the bytes that the digest and the size name. The last part is written only after the check of the
     * whole, so a receiver never has all bytes of a false layer.
     *
     * @param mayContinue asked after each mebibyte
     * @throws ImageStoreException when the source fails or gives other bytes, or the caller stops
     * @throws IOException         when {@code out} fails
     */
    static void copy(InputStream in, String digest, long size, OutputStream out, BooleanSupplier mayContinue)
            throws IOException {
        MessageDigest hash = sha256();
        byte[] buffer = new byte[BUFFER];
        long left = size;
        long nextQuestion = size - BYTES_FOR_A_QUESTION;
        while (left > 0) {
            int read = read(in, buffer, (int) Math.min(buffer.length, left));
            if (read < 0) {
                throw new ImageStoreException(ImageStoreFault.BLOCK_CHANGED);
            }
            hash.update(buffer, 0, read);
            left -= read;
            if (left == 0 && (read(in, new byte[1], 1) >= 0 || !name(hash.digest()).equals(digest))) {
                throw new ImageStoreException(ImageStoreFault.BLOCK_CHANGED);
            }
            out.write(buffer, 0, read);
            if (left > 0 && left <= nextQuestion) {
                nextQuestion = left - BYTES_FOR_A_QUESTION;
                if (!mayContinue.getAsBoolean()) {
                    throw new ImageStoreException(ImageStoreFault.STOPPED);
                }
            }
        }
    }

    private static int read(InputStream in, byte[] buffer, int length) {
        try {
            return in.read(buffer, 0, length);
        } catch (IOException e) {
            throw ImageStoreException.of(e);
        }
    }

    private static String name(byte[] sha256) {
        return "sha256:" + HexFormat.of().formatHex(sha256);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JDK", e);
        }
    }
}
