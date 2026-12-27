package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Any user of the container may write in {@code /tmp}, and a drain cannot be taken back. So only the worker's own user can
 * ask for one: the requests are in a directory that the worker made, and in no other.
 */
class PrivateDrainDirectoryTest {

    private static final UserPrincipal ANOTHER_USER = () -> "TEST-another-user";

    @TempDir
    Path tmp;

    private Path directory;

    @BeforeEach
    void name() {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"), "no modes and no links here");
        directory = tmp.resolve("spire-drain");
    }

    private DrainRequests opened() {
        DrainRequests requests = new DrainRequests(directory);
        requests.open();
        return requests;
    }

    private String mode() throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(directory));
    }

    private void assertNoneIsTaken(DrainRequests worker) throws IOException {
        DrainRequestFiles asked = DrainRequestFiles.ask(directory);

        assertEquals(0, worker.take().size());
        assertFalse(asked.isTaken());
    }

    @Test
    void theWorkerMakesItForItsOwnUserAlone() throws IOException {
        DrainRequests worker = opened();

        assertEquals("rwx------", mode());
        DrainRequestFiles.ask(directory);
        assertEquals(1, worker.take().size());
    }

    /** From a process before this rule, or from a person. */
    @Test
    void oneThatOthersMayEnterIsClosedForThem() throws IOException {
        Files.createDirectory(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxrwxrwx"));

        opened();

        assertEquals("rwx------", mode());
    }

    @Test
    void aLinkIsNotUsed() throws IOException {
        Path real = Files.createDirectory(tmp.resolve("TEST-elsewhere"));
        Files.createSymbolicLink(directory, real);

        String log = LoggedText.of(DrainRequests.class, () -> assertNoneIsTakenUnchecked(opened()));

        assertTrue(log.contains("this worker cannot be drained"), log);
    }

    private void assertNoneIsTakenUnchecked(DrainRequests worker) {
        try {
            assertNoneIsTaken(worker);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void theDirectoryOfAnotherUserIsNotUsed() throws IOException {
        Files.createDirectory(directory);
        boolean[] isOpened = new boolean[1];
        DrainRequests worker = new DrainRequests(directory) {
            @Override
            UserPrincipal ownerOf(Path file) throws IOException {
                return isOpened[0] ? super.ownerOf(file) : ANOTHER_USER;
            }
        };
        worker.open();
        isOpened[0] = true; // So only the refusal at the start can hold the request back.

        assertNoneIsTaken(worker);
    }

    /** {@code /tmp} of a pod has no sticky bit, so another user could move the directory away and put its own there. */
    @Test
    void oneThatIsPutThereLaterIsNotUsed() throws IOException {
        UserPrincipal[] now = new UserPrincipal[1];
        DrainRequests worker = new DrainRequests(directory) {
            @Override
            UserPrincipal ownerOf(Path file) throws IOException {
                return now[0] == null ? super.ownerOf(file) : now[0];
            }
        };
        worker.open();
        now[0] = ANOTHER_USER;

        assertNoneIsTaken(worker);
    }

    /** The directory passes the look, and is exchanged before the question is taken. */
    @Test
    void aQuestionOfAnotherUserIsNotTaken() throws IOException {
        DrainRequests worker = new DrainRequests(directory) {
            @Override
            UserPrincipal ownerOf(Path file) throws IOException {
                return file.endsWith(DrainRequests.TAKEN) ? ANOTHER_USER : super.ownerOf(file);
            }
        };
        worker.open();
        DrainRequestFiles.ask(directory);

        assertEquals(0, worker.take().size());
    }

    @Test
    void aLinkThatIsPutThereLaterIsNotUsed() throws IOException {
        DrainRequests worker = opened();
        Files.delete(directory);
        Files.createSymbolicLink(directory, Files.createDirectory(tmp.resolve("TEST-elsewhere")));

        assertNoneIsTaken(worker);
    }

    @Test
    void anAnswerIsNotWrittenThroughALink() throws IOException {
        DrainRequests worker = opened();
        Path request = DrainRequestFiles.ask(directory).directory();
        Path victim = Files.writeString(tmp.resolve("TEST-victim"), "TEST");
        Files.createSymbolicLink(request.resolve(DrainRequests.ANSWER + ".part"), victim);

        assertEquals(DrainRequests.Answer.NOT_WRITTEN, worker.answer(request, WorkerDrain.DRAINED));

        assertEquals("TEST", Files.readString(victim));
    }
}
