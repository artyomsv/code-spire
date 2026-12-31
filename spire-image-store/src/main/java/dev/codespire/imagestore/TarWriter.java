package dev.codespire.imagestore;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Writes a plain tar (ustar) of folders and files with short names, all of root and with no date. */
final class TarWriter {

    private static final int BLOCK = 512;

    private static final int LONGEST_NAME = 100;

    /** Eleven octal digits. */
    private static final long LARGEST_FILE = (1L << 33) - 1;

    private static final int CHECKSUM_AT = 148;

    private final OutputStream out;

    TarWriter(OutputStream out) {
        this.out = out;
    }

    /** @param name with a slash at its end */
    void folder(String name) throws IOException {
        out.write(header(name, 0, '5'));
    }

    void file(String name, byte[] content) throws IOException {
        file(name, content.length, target -> target.write(content));
    }

    /** @param content writes exactly {@code size} bytes */
    void file(String name, long size, StreamedBody.Writer content) throws IOException {
        out.write(header(name, size, '0'));
        content.write(out);
        out.write(new byte[(int) ((BLOCK - size % BLOCK) % BLOCK)]);
    }

    /** Two empty blocks end a tar. The stream stays open, because it is the caller's. */
    void end() throws IOException {
        out.write(new byte[2 * BLOCK]);
        out.flush();
    }

    private static byte[] header(String name, long size, char type) {
        if (name.length() > LONGEST_NAME || size > LARGEST_FILE) {
            throw new IllegalArgumentException("A name or a file is too long for this tar");
        }
        byte[] header = new byte[BLOCK];
        text(header, 0, name);
        text(header, 100, type == '5' ? "0000755" : "0000644");
        text(header, 108, "0000000");
        text(header, 116, "0000000");
        text(header, 124, String.format(Locale.ROOT, "%011o", size));
        text(header, 136, "00000000000");
        text(header, CHECKSUM_AT, "        ");
        header[156] = (byte) type;
        text(header, 257, "ustar");
        text(header, 263, "00");
        int sum = 0;
        for (byte value : header) {
            sum += value & 0xFF;
        }
        text(header, CHECKSUM_AT, String.format(Locale.ROOT, "%06o", sum));
        header[CHECKSUM_AT + 6] = 0;
        return header;
    }

    private static void text(byte[] header, int at, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, header, at, bytes.length);
    }
}
