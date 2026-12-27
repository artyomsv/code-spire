package dev.codespire.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Removes a directory that this process made for itself. */
public final class ScratchFiles {

    private ScratchFiles() {
    }

    /** Never throws: the container and its files end soon, and a caller's own result matters more. */
    public static void delete(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            delete(files);
        } catch (IOException left) {
            // The container's own disk goes with it.
        }
    }

    /** The walk reads the directories while the stream runs, and reports a fault there as an unchecked one. */
    static void delete(Stream<Path> files) throws IOException {
        List<Path> deepestFirst;
        try {
            deepestFirst = files.sorted(Comparator.reverseOrder()).toList();
        } catch (UncheckedIOException duringTheWalk) {
            throw duringTheWalk.getCause();
        }
        for (Path file : deepestFirst) {
            Files.deleteIfExists(file);
        }
    }
}
