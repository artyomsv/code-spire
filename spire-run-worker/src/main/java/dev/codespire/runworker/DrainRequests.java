package dev.codespire.runworker;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jboss.logging.Logger;

/**
 * The files between {@code spire-drain}, a script in the image, and {@link WorkerDrain}. A container has no other way in
 * that needs no port and no credential.
 *
 * <p>Each call of the script has a directory of its own, so no call can take the question or the answer of another one:
 * <ol>
 *   <li>The caller makes {@link #ASK}.</li>
 *   <li>The worker renames it to {@link #TAKEN}, or the caller, who waits no longer, to {@code withdrawn}. One of the two
 *       renames wins.</li>
 *   <li>The worker moves {@link #ANSWER} into place, whole, and never takes it back.</li>
 *   <li>The caller deletes the directory.</li>
 * </ol>
 *
 * <p>Not safe for threads: {@link WorkerDrain} has one lock around every call.
 */
class DrainRequests {

    /** Fixed, because the script has no way to read this worker's configuration. */
    static final Path DIRECTORY = Path.of("/tmp");

    static final String PREFIX = "spire-drain.";

    static final String ASK = "ask";

    static final String TAKEN = "taken";

    static final String ANSWER = "answer";

    private static final Logger LOG = Logger.getLogger(DrainRequests.class);

    private final Path directory;

    /** Of the last process, and still there. */
    private final Set<Path> old = new HashSet<>();

    /** Each is named in the log once, because the worker looks every second. */
    private final Set<Path> complainedOf = new HashSet<>();

    /** Nobody knows which requests are old, so none is taken. */
    private boolean isBlind;

    DrainRequests(Path directory) {
        this.directory = directory;
    }

    /** A container that is started again keeps its files, and an old question is not for the new process. */
    void clean() {
        try {
            for (Path request : all()) {
                delete(request);
            }
        } catch (IOException unread) {
            isBlind = true;
            LOG.warnf(unread, "%s could not be read: this worker cannot be drained", directory);
        }
    }

    private void delete(Path request) {
        try (Stream<Path> files = Files.walk(request)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                remove(file);
            }
        } catch (IOException | UncheckedIOException kept) {
            old.add(request);
            LOG.warnf(kept, "%s could not be deleted; it is of the last process and is not answered", request);
        }
    }

    /** A test makes it fail. */
    void remove(Path file) throws IOException {
        Files.deleteIfExists(file);
    }

    /** The requests that nobody took before. Each is the caller's to wait for from here on. */
    List<Path> take() {
        if (isBlind) {
            return List.of();
        }
        try {
            return all().stream().filter(request -> !old.contains(request)).filter(this::isTakenNow).toList();
        } catch (IOException unread) {
            complain(directory, unread);
            return List.of();
        }
    }

    private boolean isTakenNow(Path request) {
        try {
            Files.move(request.resolve(ASK), request.resolve(TAKEN), StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (NoSuchFileException notAsked) {
            return false; // Not asked yet, taken before, or withdrawn.
        } catch (IOException refused) {
            complain(request, refused);
            return false;
        }
    }

    /** @return false when the caller still waits for it, so it must be written again */
    boolean answer(Path request, String text) {
        Path begun = request.resolve(ANSWER + ".part");
        try {
            Files.writeString(begun, text + "\n");
            Files.move(begun, request.resolve(ANSWER), StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException refused) {
            if (Files.notExists(request)) {
                return true; // The caller waits no longer.
            }
            complain(request, refused);
            return false;
        }
    }

    private void complain(Path about, IOException failure) {
        if (complainedOf.add(about)) {
            LOG.warnf(failure, "%s could not be read or written; this worker tries again each second", about);
        }
    }

    private List<Path> all() throws IOException {
        List<Path> requests = new ArrayList<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(directory, PREFIX + "*")) {
            found.forEach(requests::add);
        } catch (DirectoryIteratorException broken) {
            throw broken.getCause();
        }
        return requests;
    }
}
