package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The publish cycle against a real local origin and a real bundle — no container, no daemon.
 *
 * <p>The properties under test are the ones whose failure is silent: that the gate runs BEFORE the
 * push and not merely somewhere in the method, and that a refusal stops the run rather than being
 * reported while the work goes out anyway.
 */
class PublishCycleTest extends PublishCycleFixture {
    private PublishCycle cycle(PublishRepo repo, String base) {
        return new PublishCycle(repo, base, "spire/run_1", List.of(), 10_000_000L, null, outcome);
    }

    @Test
    void aBranchThatMovedIsReportedAsItsOwnCauseNotAsAGenericPushFailure(@TempDir Path dir) throws Exception {
        // The publisher's half of the mapping had no test at all: the whole push-refusal catch was
        // unreached by this class, so both the new NON_FAST_FORWARD branch and the pre-existing one
        // were unexercised. The workspace half is tested against a real origin; this is what turns
        // that flag into the word an operator actually reads.
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path bundle = agentBundle(dir, bare, base, "echo new > NEW.md");

        // Someone else moves the branch this run is about to push to.
        Path other = dir.resolve("other");
        git(dir, "git", "clone", bare.toUri().toString(), other.toString());
        git(other, "git", "checkout", "-b", "spire/run_1");
        Files.writeString(other.resolve("moved.txt"), "a commit this run has never seen\n");
        git(other, "git", "add", ".");
        git(other, "git", "-c", "user.email=other@test", "-c", "user.name=Other", "commit", "-m", "move it");
        git(other, "git", "push", "origin", "spire/run_1");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertFalse(cycle(repo, base).handle(bundle), "a refused push ends the run");
        }

        assertTrue(written().contains("\"cause\":\"NON_FAST_FORWARD\""), written());
        assertFalse(written().contains("spire/run_1"), written());
        assertFalse(written().contains("\"event\":\"pushed\""));
    }

    @Test
    void pushesAnOrdinaryChangeAndSaysWhatItPushed(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path bundle = agentBundle(dir, bare, base, "echo new > NEW.md");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertTrue(cycle(repo, base).handle(bundle), "an allowed push lets the run continue");
        }

        assertTrue(written().contains("\"event\":\"pushed\""), written());
        assertTrue(written().contains("NEW.md"), written());
        assertFalse(rev(bare, "refs/heads/spire/run_1").isEmpty(),
                "and the commit is really on the remote");
    }

    @Test
    void refusesACiChangeAndDoesNotPushIt(@TempDir Path dir) throws Exception {
        // The property that matters is not that a refusal is REPORTED — it is that nothing reached
        // the remote. A gate that ran after the push would produce identical output.
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path bundle = agentBundle(dir, bare, base, "echo 'on: push' > .github/workflows/evil.yml");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertFalse(cycle(repo, base).handle(bundle), "a gate trip terminates the run");
        }

        assertTrue(written().contains("\"event\":\"gate_refused\""), written());
        assertTrue(written().contains(".github/workflows/evil.yml"), written());
        assertEquals("", rev(bare, "refs/heads/spire/run_1"),
                "the branch must not exist on the remote at all");
    }

    @Test
    void aRefusalSaysWhatHappenedToEachBlockedFile(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path bundle = agentBundle(dir, bare, base, "rm .github/workflows/ci.yml");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertFalse(cycle(repo, base).handle(bundle));
        }

        // Deleting CI is as much a CI change as editing it, and the operator needs to know which.
        assertTrue(written().contains("\"kind\":\"DELETED\""), written());
    }

    @Test
    void anUnreadableBundleIsReportedAndTheRunContinues(@TempDir Path dir) throws Exception {
        // Not a refusal and not a push. The agent is still working and the next checkpoint may be
        // fine, so this must not terminate the run — but it must also never be silent.
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path junk = dir.resolve("1.bundle");
        Files.writeString(junk, "not a bundle at all");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertTrue(cycle(repo, base).handle(junk));
        }

        assertTrue(written().contains("\"cause\":\"BUNDLE_UNREADABLE\""), written());
    }

    @Test
    void anOversizedBundleIsRefusedWithoutBeingRead(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path bundle = agentBundle(dir, bare, base, "echo new > NEW.md");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            PublishCycle tiny = new PublishCycle(repo, base, "spire/run_1", List.of(), 16L, null, outcome);

            assertTrue(tiny.handle(bundle), "a bomb is a bad bundle, not a gate refusal");
        }

        assertTrue(written().contains("BUNDLE_UNREADABLE"), written());
        assertEquals("", rev(bare, "refs/heads/spire/run_1"));
    }

    @Test
    void aProfileGlobProtectsMoreThanTheFloor(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        String base = rev(dir.resolve("seed"), "HEAD");
        Path bundle = agentBundle(dir, bare, base, "mkdir -p deploy && echo x > deploy/values.yaml");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            PublishCycle narrowed = new PublishCycle(repo, base, "spire/run_1",
                    List.of("deploy/**"), 10_000_000L, null, outcome);

            assertFalse(narrowed.handle(bundle));
        }

        assertTrue(written().contains("deploy/values.yaml"), written());
        assertEquals("", rev(bare, "refs/heads/spire/run_1"));
    }
}
