package dev.codespire.publisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Removes a directory of this process. */
final class TemporaryFiles {

    private TemporaryFiles() {
    }

    /** Never throws: the container and its files end soon, and a caller's own result matters more. */
    static void delete(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            List<Path> deepestFirst = files.sorted(Comparator.reverseOrder()).toList();
            for (Path file : deepestFirst) {
                Files.deleteIfExists(file);
            }
        } catch (IOException left) {
            // The container's own disk goes with it.
        }
    }
}
