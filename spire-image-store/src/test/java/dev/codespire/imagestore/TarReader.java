package dev.codespire.imagestore;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Reads a plain tar. That a real reader takes it too is shown by {@code ImageStoreRegistryIT}. */
final class TarReader {

    private static final int BLOCK = 512;

    private TarReader() {
    }

    /** The entries in their order. A folder has no bytes. */
    static Map<String, byte[]> files(byte[] tar) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        int at = 0;
        while (tar[at] != 0) {
            String name = text(tar, at, 100);
            int size = Integer.parseInt(text(tar, at + 124, 12), 8);
            files.put(name, Arrays.copyOfRange(tar, at + BLOCK, at + BLOCK + size));
            at += BLOCK + (size + BLOCK - 1) / BLOCK * BLOCK;
        }
        if (tar.length != at + 2 * BLOCK) {
            throw new IllegalStateException("the tar does not end with two empty blocks");
        }
        return files;
    }

    private static String text(byte[] tar, int at, int longest) {
        int end = at;
        while (end < at + longest && tar[end] != 0) {
            end++;
        }
        return new String(tar, at, end - at, StandardCharsets.US_ASCII);
    }
}
