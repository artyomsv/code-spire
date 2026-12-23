package dev.codespire.publisher;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.workspace.BundleProof;
import dev.codespire.workspace.GitCredential;
import dev.codespire.workspace.PublishRepo;
import dev.codespire.workspace.TimeLimit;
import dev.codespire.workspace.WorkspaceClone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A finished build goes to the build store as one bundle: the one with the ready commit. These tests prove that it is
 * enough for each of its readers. Every reader here gets that bundle from the store and has no other.
 */
class OneBundleIsEnoughTest {

    private static final GitCredential CREDENTIAL = new GitCredential("TEST-user", "TEST-secret-value");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String BRANCH = "spire/TEST";
    private static final long MAX_BYTES = 1 << 20;

    @TempDir
    Path dir;

    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final OutcomeWriter outcome = new OutcomeWriter(new PrintStream(captured, true, StandardCharsets.UTF_8));
    private final String key = KeptWorkCipher.newKey();
    private StoreServer store;

    @BeforeEach
    void start() throws Exception {
        store = new StoreServer();
    }

    @AfterEach
    void stop() {
        PublishRepo.releaseAllPackWindows();
        store.close();
    }

    @Test
    void aCheckReadsItsBuild() throws Exception {
        GitFixture f = new GitFixture(dir);
        f.commitAndBundle("one.txt", "TEST one");
        f.commitAndBundle("two.txt", "TEST two");
        String head = f.agentHead();

        Path bundles = throughTheStore(f, "TEST-run-1", f.handoff, head);
        Path workspace = dir.resolve("check");
        int exit = VerifyPrepareMain.prepare(f.originUri(), f.base, head, CREDENTIAL, workspace, bundles, MAX_BYTES, outcome);

        assertEquals(VerifyPrepareMain.PREPARED, exit, output());
        assertEquals(head, f.out(workspace, "git", "rev-parse", "HEAD"));
        assertTrue(Files.exists(workspace.resolve("one.txt")), "the earlier commit is in the one bundle too");
        assertTrue(Files.exists(workspace.resolve("two.txt")));
    }

    /** Each step gets only the bundle of the step before it, and the last bundle still has the work of all of them. */
    @Test
    void aStepAfterSeveralStepsStartsFromItsBuildAndTheLastOneIsPublished() throws Exception {
        GitFixture f = new GitFixture(dir);
        String head = f.base;
        Path bundles = null;
        for (int step = 1; step <= 3; step++) {
            Path workspace = dir.resolve("step-" + step);
            CloneMain.populate(f.originUri(), f.base, BRANCH, workspace, CREDENTIAL, "TEST-user",
                    bundles == null ? null : new CloneMain.Checkpoint(head, bundles, MAX_BYTES));
            assertEquals(head, f.out(workspace, "git", "rev-parse", "HEAD"), "step " + step + " starts at the step before");

            Path handoff = Files.createDirectories(dir.resolve("handoff-" + step));
            commitTwice(f, workspace, handoff, step);
            head = f.out(workspace, "git", "rev-parse", "HEAD");
            bundles = throughTheStore(f, "TEST-run-" + step, handoff, head);
        }

        PublisherConfig config = new PublisherConfig(f.originUri(), "main", f.base, BRANCH, List.of(), MAX_BYTES, null,
                bundles, null);
        PublicationPolicy permit = PublicationPolicy.permitted(head, NOW, NOW.plusSeconds(60),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertEquals(0, PublisherMain.publish(config, permit, outcome), output());
        assertEquals(head, f.out(f.bare, "git", "rev-parse", "refs/heads/" + BRANCH));
        assertEquals("7", f.out(f.bare, "git", "rev-list", "--count", BRANCH), "the base and two commits of each step");
    }

    /** A repair starts from the stored build and then merges the base, as from the disk (artyomsv/code-spire#694). */
    @Test
    void aBuildThatStartsFromTheStoreStillMergesItsBaseFirst() throws Exception {
        GitFixture f = new GitFixture(dir);
        f.commitAndBundle("one.txt", "TEST one");
        String head = f.agentHead();
        Path bundles = throughTheStore(f, "TEST-run-1", f.handoff, head);
        Path seed = f.root.resolve("seed");
        Files.writeString(seed.resolve("base.txt"), "TEST the base moved\n");
        f.run(seed, "git", "add", "-A");
        f.run(seed, "git", "commit", "-m", "TEST base moved");
        f.run(seed, "git", "push", "origin", "main");
        String moved = f.out(seed, "git", "rev-parse", "HEAD");

        Path workspace = dir.resolve("repair");
        CloneMain.populate(new WorkspaceClone.CloneRequest(f.originUri(), f.base, BRANCH, workspace, CREDENTIAL,
                "TEST-user", "TEST-user@factory.invalid", "main", null), new CloneMain.Checkpoint(head, bundles, MAX_BYTES), moved);

        assertEquals(head + " " + moved, f.out(workspace, "git", "log", "-1", "--format=%P"));
        assertTrue(Files.exists(workspace.resolve("one.txt")) && Files.exists(workspace.resolve("base.txt")));
    }

    /** As the agent image does it: every bundle goes from the run's base, also in a step that started later. */
    private static void commitTwice(GitFixture f, Path workspace, Path handoff, int step) throws Exception {
        f.run(workspace, "git", "config", "user.email", "TEST@factory.invalid");
        f.run(workspace, "git", "config", "user.name", "TEST");
        for (int commit = 1; commit <= 2; commit++) {
            Files.writeString(workspace.resolve("step-" + step + "-" + commit + ".txt"), "TEST\n");
            f.run(workspace, "git", "add", "-A");
            f.run(workspace, "git", "commit", "-m", "TEST step " + step + " commit " + commit);
            f.run(workspace, "git", "bundle", "create", handoff.resolve(commit + ".bundle").toString(), f.base + "..HEAD");
        }
    }

    /** As the gate does it, with a clone of its own. */
    private String proved(GitFixture f, Path handoff, String head) throws Exception {
        try (PublishRepo clone = PublishRepo.cloneBranch(f.originUri(), "main", Files.createTempDirectory(dir, "gate-"), CREDENTIAL);
             BundleProof proof = BundleProof.beforeAnyBundle(clone, f.base)) {
            return proof.digestOfOneThatRebuilds(new BundleProof.Question(handoff, head, MAX_BYTES, TimeLimit.NONE)).orElseThrow();
        }
    }

    /** Uploads the build, reads it back into a new directory and says where: that directory has one bundle only. */
    private Path throughTheStore(GitFixture f, String run, Path handoff, String head) throws Exception {
        String object = run + "-object";
        boolean stored = new HandoffUpload(Map.of(
                StoreSettings.PUT_URL, store.link(object), StoreSettings.KEY, key, StoreSettings.RUN, run,
                HandoffDirectory.VARIABLE, handoff.toString()), StoreBudget.startedNow(Map.of())).run(proved(f, handoff, head), outcome);
        assertTrue(stored, output());

        Path read = dir.resolve("read-" + run);
        StoredHandoff.fetch(Map.of(StoreSettings.GET_URL, store.link(object), StoreSettings.KEY, key,
                StoreSettings.RUN, run), new StoredHandoff.Wanted(head, read));
        try (Stream<Path> files = Files.list(read)) {
            assertEquals(List.of(StoredHandoff.BUNDLE), files.map(file -> file.getFileName().toString()).toList());
        }
        return read;
    }

    private String output() {
        return captured.toString(StandardCharsets.UTF_8);
    }
}
