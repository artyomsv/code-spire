package dev.codespire.publisher;

import dev.codespire.secrets.SealedEnvelope;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Optional;

/**
 * The sign-in pod's courier (M5 slice 5): reads the sign-in command's result file once and turns it into one sealed
 * line that only the run worker's one-time private key opens, or {@link SealedEnvelope#NONE}.
 *
 * <p>The file is a credential. Nothing here prints, logs or throws its text: every failure, the read's own exception
 * included, becomes {@code NONE} with no message. A symbolic link is never followed, so a sign-in command cannot point
 * the courier at another file of the pod.
 */
final class Courier {

    /** How a file's bytes are read; a seam so a test can make the read fail. */
    @FunctionalInterface
    interface FileSource {
        /** @return the bytes of a regular file of 1 to {@link SealedEnvelope#MAX_PLAIN_BYTES} bytes, else empty */
        Optional<byte[]> read(Path file) throws IOException;
    }

    private final Path file;

    private final PublicKey to;

    private final FileSource source;

    Courier(Path file, PublicKey to) {
        this(file, to, Courier::readRegularFile);
    }

    Courier(Path file, PublicKey to, FileSource source) {
        this.file = file;
        this.to = to;
        this.source = source;
    }

    /** @return the one line to print: a sealed envelope of the file, or {@link SealedEnvelope#NONE} */
    String line() {
        Optional<byte[]> plain;
        try {
            plain = source.read(file);
        } catch (IOException | RuntimeException e) {
            return SealedEnvelope.NONE;
        }
        if (plain.isEmpty()) {
            return SealedEnvelope.NONE;
        }
        byte[] bytes = plain.orElseThrow();
        try {
            return SealedEnvelope.seal(bytes, to);
        } catch (RuntimeException e) {
            return SealedEnvelope.NONE;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * Checks the attributes without following a link, then reads through a channel opened without following one, at
     * most one byte over the bound: a file that grew between the check and the read is still refused.
     */
    static Optional<byte[]> readRegularFile(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() < 1
                || attributes.size() > SealedEnvelope.MAX_PLAIN_BYTES) {
            return Optional.empty();
        }
        try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS)) {
            return bounded(channel);
        }
    }

    private static Optional<byte[]> bounded(SeekableByteChannel channel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(SealedEnvelope.MAX_PLAIN_BYTES + 1);
        int read;
        do {
            read = channel.read(buffer);
        } while (read >= 0 && buffer.hasRemaining());
        int length = buffer.position();
        byte[] whole = buffer.array();
        try {
            if (length < 1 || length > SealedEnvelope.MAX_PLAIN_BYTES) {
                return Optional.empty();
            }
            return Optional.of(Arrays.copyOf(whole, length));
        } finally {
            Arrays.fill(whole, (byte) 0);
        }
    }
}
