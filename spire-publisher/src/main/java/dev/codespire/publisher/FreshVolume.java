package dev.codespire.publisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * A new block volume is not an empty directory: its file system holds {@code lost+found}, and a clone refuses a
 * destination that holds anything. A directory on a node's own disk has none, which is why only a cluster with network
 * or block storage met this (found live on Longhorn, 2026-12-19).
 */
final class FreshVolume {
    static final String LOST_AND_FOUND = "lost+found";

    private FreshVolume() {
    }

    /**
     * Removes the file system's own empty {@code lost+found} from {@code root}. Anything else stays, and so does a
     * {@code lost+found} that holds a file: the clone then refuses the directory and names it.
     */
    static void clear(Path root) throws IOException {
        Path found = root.resolve(LOST_AND_FOUND);
        if (!Files.isDirectory(found)) {
            return;
        }
        try (Stream<Path> entries = Files.list(found)) {
            if (entries.findAny().isPresent()) {
                return;
            }
        }
        Files.delete(found);
    }
}
