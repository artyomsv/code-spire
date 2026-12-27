package dev.codespire.runworker;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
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
 * <p>All of them are in one directory that the worker makes and that only its own user may enter: in {@code /tmp} itself any
 * user of the container could ask for a drain, which cannot be taken back. A directory that is a link, or of another user, is
 * not used, and then this worker cannot be drained.
 *
 * <p>Each call of the script has a directory of its own in there, so no call can take the question or the answer of another one:
 * <ol>
 *   <li>The caller makes {@link #ASK}.</li>
 *   <li>The worker renames it to {@link #TAKEN}, or the caller, who waits no longer, to {@code withdrawn}. One of the two
 *       renames wins.</li>
 *   <li>The worker moves {@link #ANSWER} into place, whole, and never takes it back.</li>
 *   <li>The caller renames the directory to one with {@link #WITHDRAWN}, so that its question is not taken and no answer
 *       comes into it any more. It looks for an answer once more, and deletes it.</li>
 * </ol>
 *
 * <p>Not safe for threads: {@link WorkerDrain} has one lock around every call.
 */
class DrainRequests {

    /** Fixed, because the script has no way to read this worker's configuration. */
    static final Path DIRECTORY = Path.of("/tmp/spire-drain");

    static final String PREFIX = "spire-drain.";

    /** Before the name of a directory whose call is over. It must not begin as {@link #PREFIX} does. */
    static final String WITHDRAWN = ".withdrawn-";

    static final String ASK = "ask";

    static final String TAKEN = "taken";

    static final String ANSWER = "answer";

    private static final Logger LOG = Logger.getLogger(DrainRequests.class);

    private final Path directory;

    /** Of the last process, and still there. */
    private final Set<Path> old = new HashSet<>();

    /** Each is named in the log once, because the worker looks every second. */
    private final Set<Path> complainedOf = new HashSet<>();

    /** The user of this process. Null until {@link #open} has the directory, and then no request is taken. */
    private UserPrincipal self;

    DrainRequests(Path directory) {
        this.directory = directory;
    }

    /**
     * Makes the directory, or takes the one of the last process: a container that is started again keeps its files. An old
     * question is not for the new process, so each one goes first.
     */
    void open() {
        try {
            UserPrincipal user = made();
            for (Path request : named("{" + PREFIX + "," + WITHDRAWN + "}*")) {
                delete(request);
            }
            self = user;
        } catch (IOException refused) {
            LOG.warnf(refused, "%s could not be made, or is not this worker's own: this worker cannot be drained", directory);
        }
    }

    /** @return the user of this process, who has the directory alone */
    private UserPrincipal made() throws IOException {
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException ofTheLastProcess) {
            LOG.debugf("%s is there already", directory);
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("it is a link or a file");
        }
        Path probe = Files.createTempFile(directory, "owner", null);
        UserPrincipal user = Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS);
        Files.delete(probe);
        if (!user.equals(ownerOf(directory))) {
            throw new IOException("it is the directory of another user");
        }
        // Not at its making: a mode given there is cut by the umask, and one from before may let others in. Null on Windows.
        PosixFileAttributeView mode =
                Files.getFileAttributeView(directory, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (mode != null) {
            mode.setPermissions(PosixFilePermissions.fromString("rwx------"));
        }
        return user;
    }

    /** A test names another user. */
    UserPrincipal ownerOf(Path file) throws IOException {
        return Files.getOwner(file, LinkOption.NOFOLLOW_LINKS);
    }

    /** Asked at each look: whoever may write in {@code /tmp} may put another directory in its place, where it has no sticky bit. */
    private void requireOwn() throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !self.equals(ownerOf(directory))) {
            throw new IOException("it is not the directory that this worker made");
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
        if (self == null) {
            return List.of();
        }
        try {
            requireOwn();
            return named(PREFIX + "*").stream().filter(request -> !old.contains(request)).filter(this::isTakenNow).toList();
        } catch (IOException unread) {
            complain(directory, unread);
            return List.of();
        }
    }

    private boolean isTakenNow(Path request) {
        try {
            Files.move(request.resolve(ASK), request.resolve(TAKEN), StandardCopyOption.ATOMIC_MOVE);
            // Asked of the question too: the directory can be exchanged after it was looked at, but nobody can make a file of
            // this user.
            if (!self.equals(ownerOf(request.resolve(TAKEN)))) {
                throw new IOException("another user asked");
            }
            return true;
        } catch (NoSuchFileException notAsked) {
            return false; // Not asked yet, taken before, or withdrawn.
        } catch (IOException refused) {
            complain(request, refused);
            return false;
        }
    }

    /** What became of one answer. */
    enum Answer {
        /** The caller finds it. Whether it still reads it nobody can say. */
        WRITTEN,
        /** The caller waits no longer, so nobody was told. */
        NOBODY_WAITS,
        /** The caller still waits for it, so it must be written again. */
        NOT_WRITTEN
    }

    Answer answer(Path request, String text) {
        try {
            write(request, text);
            return Answer.WRITTEN;
        } catch (IOException refused) {
            if (Files.notExists(request)) {
                return Answer.NOBODY_WAITS;
            }
            complain(request, refused);
            return Answer.NOT_WRITTEN;
        }
    }

    /** Whole or not at all, and never into a file that was there: that may be a link to another one. */
    private static void write(Path request, String text) throws IOException {
        Path begun = Files.createFile(request.resolve(ANSWER + ".part"));
        try {
            Files.writeString(begun, text + "\n", StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            Files.move(begun, request.resolve(ANSWER), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException half) {
            Files.deleteIfExists(begun);
            throw half;
        }
    }

    private void complain(Path about, IOException failure) {
        if (complainedOf.add(about)) {
            LOG.warnf(failure, "%s could not be read or written; this worker tries again each second", about);
        }
    }

    private List<Path> named(String pattern) throws IOException {
        List<Path> requests = new ArrayList<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(directory, pattern)) {
            found.forEach(requests::add);
        } catch (DirectoryIteratorException broken) {
            throw broken.getCause();
        }
        return requests;
    }
}
