package dev.codespire.publisher;

import dev.codespire.workspace.GitCredential;
import dev.codespire.workspace.PublishRepo;
import dev.codespire.workspace.WorkspaceClone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The init clone of a land fix against a real local origin; {@code git} must be on PATH. */
class CloneMainTest {
    @Test void onlyMissingSettingsCanSupplyDiagnosticText() {
        var missing = org.junit.jupiter.api.Assertions.assertThrows(Env.Missing.class,
                () -> Env.required(java.util.Map.of(), "SPIRE_REMOTE_URI"));
        assertTrue(Env.diagnostic(missing, "invalid").contains("SPIRE_REMOTE_URI"));
        assertTrue(Env.diagnostic(new IllegalStateException("TEST-secret"), "invalid").equals("invalid"));
    }

    static final GitCredential CREDENTIAL = new GitCredential("TEST-user", "TEST-secret-value");
    @TempDir Path dir;

    @AfterEach void release() { PublishRepo.releaseAllPackWindows(); }

    /**
     * A land fix merges the pull request's base into the item branch, so the agent needs the base in its clone.
     * Removing {@code origin} deletes {@code refs/remotes/origin/*}; the base must survive under its own namespace.
     */
    @Test void theFetchedBaseSurvivesRemoteRemoval() throws Exception {
        GitFixture f = new GitFixture(dir);
        Path seed = f.root.resolve("seed");
        Files.writeString(seed.resolve("BASE.md"), "TEST base moved\n");
        f.run(seed, "git", "add", "-A");
        f.run(seed, "git", "commit", "-m", "TEST base moves");
        f.run(seed, "git", "push", "origin", "HEAD:refs/heads/TEST-main");
        String baseTip = f.out(seed, "git", "rev-parse", "HEAD");
        assertNotEquals(f.base, baseTip);

        Path ws = dir.resolve("ws");
        CloneMain.populate(f.originUri(), f.base, "spire/work-TEST", ws, CREDENTIAL, "TEST-user", null, "TEST-main");

        assertEquals(baseTip, f.out(ws, "git", "rev-parse", "--verify", "refs/spire-base/TEST-main"));
        assertEquals(f.base, f.out(ws, "git", "rev-parse", "HEAD"), "the branch still starts at the base commit");
        assertEquals("", f.out(ws, "git", "remote"), "the workspace keeps no remote");
    }

    @Test void withoutAFetchBranchNoBaseRefIsKept() throws Exception {
        GitFixture f = new GitFixture(dir);
        Path ws = dir.resolve("ws");
        CloneMain.populate(f.originUri(), f.base, "spire/work-TEST", ws, CREDENTIAL, "TEST-user", null, null);

        assertEquals("", f.out(ws, "git", "for-each-ref", "refs/spire-base/"));
    }

    /** A fork's head is on no branch; init reads it from the pull ref named in {@code SPIRE_FETCH_REF}. */
    @Test void theFetchRefReachesPopulate() throws Exception {
        GitFixture f = new GitFixture(dir);
        Path seed = f.root.resolve("seed");
        f.run(seed, "git", "checkout", "-b", "TEST-fork");
        Files.writeString(seed.resolve("FORK.md"), "TEST fork\n");
        f.run(seed, "git", "add", "-A");
        f.run(seed, "git", "commit", "-m", "TEST fork");
        String forkHead = f.out(seed, "git", "rev-parse", "HEAD");
        f.run(seed, "git", "push", "origin", "HEAD:refs/pull/7/head");

        Path ws = dir.resolve("ws");
        CloneMain.populate(new WorkspaceClone.CloneRequest(f.originUri(), forkHead, "spire/review-7", ws, CREDENTIAL,
                "TEST-user", "TEST-user@factory.invalid", null, "refs/pull/7/head"), null);

        assertEquals(forkHead, f.out(ws, "git", "rev-parse", "HEAD"));
        assertEquals("TEST fork", Files.readString(ws.resolve("FORK.md")).trim());
    }

    /** A build's init names no depth and clones everything; a review's names one; nonsense is refused, never guessed. */
    @Test void theCloneDepthIsReadFromTheEnvironment() {
        assertEquals(0, CloneMain.depthOf(Map.of()));
        assertEquals(0, CloneMain.depthOf(Map.of("SPIRE_CLONE_DEPTH", " ")));
        assertEquals(100, CloneMain.depthOf(Map.of("SPIRE_CLONE_DEPTH", "100")));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> CloneMain.depthOf(Map.of("SPIRE_CLONE_DEPTH", "0"))).getMessage().contains("at least 1"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> CloneMain.depthOf(Map.of("SPIRE_CLONE_DEPTH", "deep"))).getMessage().contains("not a number"));
    }

    /** Reject a malformed base before cloning and keep the validation exception out of the report. */
    @Test void aBaseTipThatIsNoFullShaIsCloneFailed() {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Map<String, String> env = Map.of(
                "SPIRE_REMOTE_URI", "https://forge.example.com/TEST/repo.git",
                "SPIRE_BRANCH", "spire/work-TEST",
                "SPIRE_BASE_COMMIT", "0123456789abcdef0123456789abcdef01234567",
                "SPIRE_CLONE_USERNAME", "TEST-user",
                "SPIRE_CLONE_SECRET", "TEST-secret-value",
                "SPIRE_WORKSPACE_DIR", dir.resolve("ws").toString(),
                "SPIRE_MERGED_BASE_TIP", "refs/heads/TEST-private-tip");

        assertEquals(1, CloneMain.run(env, new PrintStream(captured, true)));

        String text = captured.toString();
        assertTrue(text.contains("CLONE_FAILED"), text);
        assertTrue(text.contains("The operation failed"), text);
        assertFalse(text.contains("SPIRE_MERGED_BASE_TIP"), text);
        assertFalse(text.contains("TEST-private-tip"), text);
        assertFalse(Files.exists(dir.resolve("ws")));
    }

    /** A clone that starts from a build store has a link and a key, and whatever it says of a failure must hold neither. */
    @Test void aFailureThatQuotesTheLinkAndTheKeyIsCleaned() {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        String link = "https://store.example.test/TEST-object" + StoreServer.QUERY;
        Map<String, String> env = Map.of(
                "SPIRE_REMOTE_URI", "https://forge.example.com/TEST/repo.git",
                "SPIRE_BRANCH", "spire/work-TEST",
                "SPIRE_BASE_COMMIT", "0123456789abcdef0123456789abcdef01234567",
                "SPIRE_CLONE_USERNAME", "TEST-user",
                "SPIRE_CLONE_SECRET", "TEST-secret-value",
                "SPIRE_WORKSPACE_DIR", dir.resolve("ws").toString(),
                StoreSettings.GET_URL, link,
                StoreSettings.KEY, "TEST-data-key-0123456789",
                "SPIRE_CLONE_DEPTH", "GET " + link + " with TEST-data-key-0123456789"); // Its refusal quotes the value.

        assertEquals(1, CloneMain.run(env, new PrintStream(captured, true)));

        String text = captured.toString();
        assertTrue(text.contains("CLONE_FAILED"), text);
        assertTrue(text.contains("The operation failed"), text);
        assertFalse(text.contains("SPIRE_CLONE_DEPTH") || text.contains("TEST-object"), text);
        assertFalse(text.contains(StoreServer.SIGNATURE) || text.contains("X-Amz-"), text);
        assertFalse(text.contains("TEST-data-key-0123456789"), text);
    }

    /** {@code run} reports a malformed ref as CLONE_FAILED, before any network call. */
    @Test void aBadFetchRefIsCloneFailed() {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Map<String, String> env = Map.of(
                "SPIRE_REMOTE_URI", "https://forge.example.com/TEST/repo.git",
                "SPIRE_BRANCH", "spire/review-7",
                "SPIRE_BASE_COMMIT", "0123456789abcdef0123456789abcdef01234567",
                "SPIRE_CLONE_USERNAME", "TEST-user",
                "SPIRE_CLONE_SECRET", "TEST-secret-value",
                "SPIRE_WORKSPACE_DIR", dir.resolve("ws").toString(),
                "SPIRE_FETCH_REF", "refs/heads/main");

        int exit = CloneMain.run(env, new PrintStream(captured, true));

        assertEquals(1, exit);
        String text = captured.toString();
        assertTrue(text.contains("CLONE_FAILED"), text);
        assertFalse(text.contains("refs/heads/main"), text);
        assertFalse(Files.exists(dir.resolve("ws")));
    }
}
