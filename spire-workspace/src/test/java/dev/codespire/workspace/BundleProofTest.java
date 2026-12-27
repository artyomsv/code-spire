package dev.codespire.workspace;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which bundle is enough alone, with real git bundles; {@code git} must be on PATH. */
class BundleProofTest {

    private static final long MAX_BYTES = 1 << 20;

    @TempDir
    Path dir;

    private CheckpointBundlesTest.Fixture git;

    @BeforeEach
    void start() throws Exception {
        git = new CheckpointBundlesTest.Fixture(dir);
        git.commitAndBundle("one.txt", "TEST one");
    }

    @AfterEach
    void release() {
        PublishRepo.releaseAllPackWindows();
    }

    @Test
    void theNewestBundleWithTheHeadIsNamedByItsDigest() throws Exception {
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(Optional.of(digest(2)), proved(git.agentHead(), TimeLimit.NONE));
    }

    /** Its header still names the head, so a look at the header alone would choose it. */
    @Test
    void aNewerBundleThatWasCutIsPassedOver() throws Exception {
        byte[] whole = Files.readAllBytes(bundle(1));
        Files.write(bundle(2), Arrays.copyOf(whole, whole.length - 30));

        assertEquals(Optional.of(digest(1)), proved(git.agentHead(), TimeLimit.NONE));
    }

    /** The publisher read the first bundle too, but whoever reads the object gets the second one alone. */
    @Test
    void aBundleThatNeedsAnotherOneIsNotEnough() throws Exception {
        String first = git.agentHead();
        git.commitAndBundle("two.txt", "TEST two");
        git.run(git.agent, "git", "bundle", "create", bundle(2).toString(), first + "..HEAD");

        assertEquals(Optional.empty(), proved(git.agentHead(), TimeLimit.NONE));
    }

    /** The pack is whole and starts at the base, but the files of the commit are not in it. */
    @Test
    void aBundleWithoutTheFilesOfItsCommitIsNotEnough() throws Exception {
        String head = git.agentHead();
        Path pack = dir.resolve("TEST.pack");
        Process packed = new ProcessBuilder("git", "pack-objects", "--stdout").directory(git.agent.toFile())
                .redirectOutput(pack.toFile()).start();
        packed.getOutputStream().write((head + "\n").getBytes(StandardCharsets.US_ASCII));
        packed.getOutputStream().close();
        assertEquals(0, packed.waitFor());
        Files.write(bundle(1), ("# v2 git bundle\n-" + git.base + " TEST base\n" + head + " HEAD\n\n")
                .getBytes(StandardCharsets.US_ASCII));
        Files.write(bundle(1), Files.readAllBytes(pack), java.nio.file.StandardOpenOption.APPEND);

        assertEquals(Optional.empty(), proved(head, TimeLimit.NONE));
    }

    /** The pod's disk is counted for one of them, and a build has up to 500 bundles. */
    @Test
    void aBundleThatDoesNotRebuildLeavesNoRepository() throws Exception {
        byte[] whole = Files.readAllBytes(bundle(1));
        Files.write(bundle(1), Arrays.copyOf(whole, whole.length - 30));
        try (PublishRepo clone = PublishRepo.cloneBranch(git.bare.toUri().toString(), "main", scratch(), null);
             BundleProof proof = BundleProof.beforeAnyBundle(clone, git.base)) {
            assertEquals(Optional.empty(), proof.digestOfOneThatRebuilds(new BundleProof.Question(git.handoff, git.agentHead(),
                    MAX_BYTES, TimeLimit.NONE)));

            assertTrue(Files.exists(proof.directory().resolve("incoming.bundle")), "no bundle was tried");
            try (Stream<Path> left = Files.list(proof.directory())) {
                assertEquals(0, left.filter(file -> file.getFileName().toString().startsWith("rebuilt-")).count());
            }
        }
    }

    @Test
    void aHeadThatNoBundleHasIsNotProved() throws Exception {
        assertEquals(Optional.empty(), proved("c".repeat(40), TimeLimit.NONE));
    }

    @Test
    void aBundleOverTheCapIsNotProved() throws Exception {
        try (PublishRepo clone = PublishRepo.cloneBranch(git.bare.toUri().toString(), "main", scratch(), null);
             BundleProof proof = BundleProof.beforeAnyBundle(clone, git.base)) {
            assertEquals(Optional.empty(), proof.digestOfOneThatRebuilds(new BundleProof.Question(git.handoff, git.agentHead(),
                    Files.size(bundle(1)) - 1, TimeLimit.NONE)));
        }
    }

    /** The end of the time is said, and it is not the same as a build that cannot be rebuilt. */
    @Test
    void theProofStopsAtTheEndOfItsTime() throws Exception {
        AtomicInteger questions = new AtomicInteger();
        assertTrue(proved(git.agentHead(), questions::incrementAndGet).isPresent());
        // One for the bundle, one for its copy, one for its digest; git asks when it wants to.
        assertTrue(questions.get() >= 3, "asked " + questions);
        for (int allowed = 0; allowed < questions.get(); allowed++) {
            TimeLimit time = afterThisMany(allowed);
            assertThrows(OverException.class, () -> proved(git.agentHead(), time), "after " + allowed);
        }
    }

    @Test
    void theNamedBundleIsCopiedAlsoWhenANewerOneIsThere() throws Exception {
        String wanted = digest(1);
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(wanted, digestOf(CheckpointBundles.copyOf(wanted(wanted, TimeLimit.NONE), scratch())));
    }

    @Test
    void aBundleThatIsNotTheNamedOneIsNotCopied() throws Exception {
        Path store = scratch();

        assertThrows(NoSuchFileException.class,
                () -> CheckpointBundles.copyOf(wanted("0".repeat(64), TimeLimit.NONE), store));
    }

    /** In the middle of a bundle too, and not "missing", which would be said when the search simply ended. */
    @Test
    void theSearchForTheNamedBundleStopsAtTheEndOfItsTime() throws Exception {
        Path store = scratch();
        for (int allowed = 0; allowed < 3; allowed++) {
            TimeLimit time = afterThisMany(allowed);
            assertThrows(OverException.class, () -> CheckpointBundles.copyOf(wanted("0".repeat(64), time), store),
                    "after " + allowed);
        }
    }

    @Test
    void aFaultDuringTheWalkIsNoUncheckedException() {
        Stream<Path> broken = Stream.of(dir).peek(file -> {
            throw new UncheckedIOException(new IOException("TEST disk"));
        });

        assertThrows(IOException.class, () -> ScratchFiles.delete(broken));
    }

    @Test
    void theScratchFilesAreRemoved() throws Exception {
        Path scratch = scratch();
        Files.writeString(Files.createDirectories(scratch.resolve("TEST/deep")).resolve("file"), "TEST");

        ScratchFiles.delete(scratch);

        assertFalse(Files.exists(scratch));
        assertTrue(Files.exists(dir));
    }

    private Optional<String> proved(String head, TimeLimit time) throws Exception {
        try (PublishRepo clone = PublishRepo.cloneBranch(git.bare.toUri().toString(), "main", scratch(), null);
             BundleProof proof = BundleProof.beforeAnyBundle(clone, git.base)) {
            for (int number = 1; Files.exists(bundle(number)); number++) {
                readByTheGate(clone, bundle(number));
            }
            return proof.digestOfOneThatRebuilds(new BundleProof.Question(git.handoff, head, MAX_BYTES, time));
        }
    }

    /** The gate reads every bundle first, so its clone holds the objects of all of them. */
    private static void readByTheGate(PublishRepo clone, Path bundle) throws Exception {
        try {
            clone.fetchBundle(bundle, MAX_BYTES);
        } catch (IOException | org.eclipse.jgit.api.errors.GitAPIException unreadable) {
            // The gate reports it and reads on.
        }
    }

    private CheckpointBundles.Wanted wanted(String sha256, TimeLimit time) {
        return new CheckpointBundles.Wanted(git.handoff, sha256, MAX_BYTES, time);
    }

    private Path scratch() throws IOException {
        return Files.createTempDirectory(dir, "scratch-");
    }

    private Path bundle(int number) {
        return git.handoff.resolve(number + ".bundle");
    }

    private String digest(int number) throws Exception {
        return digestOf(bundle(number));
    }

    private static String digestOf(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    /** A time that is over after it was asked so many times, and stays over. */
    private static TimeLimit afterThisMany(int allowed) {
        AtomicInteger asked = new AtomicInteger();
        return () -> {
            if (asked.getAndIncrement() >= allowed) {
                throw new OverException();
            }
        };
    }

    private static final class OverException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
