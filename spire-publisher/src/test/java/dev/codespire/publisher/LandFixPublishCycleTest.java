package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LandFixPublishCycleTest extends PublishCycleFixture {
    @Test
    void aMovedRemoteHeadRefusesThePush(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        Path seed = dir.resolve("seed");
        String base = rev(seed, "HEAD");
        git(seed, "git", "push", "origin", "main:" + ITEM_BRANCH);
        Path bundle = agentBundle(dir, bare, base, "echo TEST-fix > FIX.md");
        String tip = rev(dir.resolve("agent-ws"), "HEAD");

        // A person pushes to the pull request's branch after the land gate was approved.
        Path other = dir.resolve("other");
        git(dir, "git", "clone", "--branch", ITEM_BRANCH, bare.toUri().toString(), other.toString());
        Files.writeString(other.resolve("TEST-moved.txt"), "TEST a commit the fix has never seen\n");
        git(other, "git", "add", ".");
        git(other, "git", "-c", "user.email=TEST@example.test", "-c", "user.name=TEST", "commit", "-m", "TEST move");
        git(other, "git", "push", "origin", ITEM_BRANCH);
        String moved = rev(other, "HEAD");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertFalse(landFix(repo, base, tip, null).handle(bundle), "a moved branch ends the run");
        }

        assertTrue(written().contains("\"cause\":\"REMOTE_HEAD_MOVED\""), written());
        assertFalse(written().contains("\"event\":\"pushed\""), written());
        assertEquals(moved, rev(bare, "refs/heads/" + ITEM_BRANCH), "the person's commit is untouched");
    }

    @Test
    void theExpectedRemoteHeadPublishes(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        Path seed = dir.resolve("seed");
        String base = rev(seed, "HEAD");
        git(seed, "git", "push", "origin", "main:" + ITEM_BRANCH);
        Path bundle = agentBundle(dir, bare, base, "echo TEST-fix > FIX.md");
        String tip = rev(dir.resolve("agent-ws"), "HEAD");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            PublishCycle cycle = landFix(repo, base, tip, null);
            assertTrue(cycle.handle(bundle));
            assertTrue(cycle.finish());
        }

        assertTrue(written().contains("\"event\":\"pushed\""), written());
        assertEquals(tip, rev(bare, "refs/heads/" + ITEM_BRANCH));
    }

    @Test
    void anUnavailableBaseTipIsNotPushed(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        Path seed = dir.resolve("seed");
        String base = rev(seed, "HEAD");
        git(seed, "git", "push", "origin", "main:" + ITEM_BRANCH);
        Path bundle = agentBundle(dir, bare, base, "echo TEST-fix > FIX.md");
        String tip = rev(dir.resolve("agent-ws"), "HEAD");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertFalse(landFix(repo, base, tip, "f".repeat(40)).handle(bundle), "a base tip the run cannot use ends it");
        }

        assertTrue(written().contains("\"cause\":\"BASE_TIP_UNAVAILABLE\""), written());
        assertEquals(base, rev(bare, "refs/heads/" + ITEM_BRANCH), "nothing was pushed");
    }

    private PublishCycle heldLandFix(PublishRepo repo, String approved, String mergedBaseTip) {
        PublicationPolicy held = PublicationPolicy.fromEnv(PublicationPolicy.Mode.HELD,
                Map.of("SPIRE_MERGED_BASE_TIP", mergedBaseTip));
        return new PublishCycle(repo, approved, ITEM_BRANCH, List.of(), 10_000_000L, null, outcome, held, "main");
    }

    /**
     * The held build of a land fix that merged its base gates with the same base tip as its permit will, or it
     * refuses the base's workflow edit before any checkpoint, verify or permit exists.
     */
    @Test
    void aHeldLandFixCheckpointsABaseMergeOfAProtectedPath(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        MergedBase merge = mergedBase(dir, bare);
        Path bundle = merge.bundle(dir);

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertTrue(heldLandFix(repo, merge.approved(), merge.baseTip()).handle(bundle), written());
        }

        assertTrue(written().contains("\"event\":\"checkpoint\""), written());
        assertFalse(written().contains("gate_refused"), written());
    }

    @Test
    void aHeldLandFixThatRevertsTheBasesWorkflowIsRefused(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        MergedBase merge = mergedBase(dir, bare);
        git(merge.ws(), "git", "checkout", merge.approved(), "--", ".github/workflows/ci.yml");
        git(merge.ws(), "git", "commit", "-m", "TEST agent restores the approved workflow");
        Path bundle = merge.bundle(dir);

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            assertFalse(heldLandFix(repo, merge.approved(), merge.baseTip()).handle(bundle),
                    "a reverted base workflow ends the run");
        }

        assertTrue(written().contains("gate_refused"), written());
        assertTrue(written().contains(".github/workflows/ci.yml"), written());
        assertFalse(written().contains("\"event\":\"checkpoint\""), written());
    }

    /**
     * A failed-check fix has no base tip to excuse anything, but its agent still sees the base. A head whose tree
     * equals the approved head's after merging and reverting the base is judged on its landing, against the base
     * as the publisher's own clone holds it.
     */
    @Test
    void aFixWithoutABaseTipThatRevertsTheBaseIsNotPushed(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        MergedBase merge = mergedBase(dir, bare);
        git(merge.ws(), "git", "checkout", merge.approved(), "--", ".github/workflows/ci.yml");
        git(merge.ws(), "git", "commit", "-m", "TEST agent restores the approved workflow");
        Path bundle = merge.bundle(dir);
        String tip = rev(merge.ws(), "HEAD");

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), ITEM_BRANCH,
                dir.resolve("publish"), null)) {
            assertFalse(landFix(repo, merge.approved(), tip, null).handle(bundle), "a reverted base workflow ends the run");
        }

        assertTrue(written().contains("gate_refused"), written());
        assertTrue(written().contains(".github/workflows/ci.yml"), written());
        assertEquals(merge.approved(), rev(bare, "refs/heads/" + ITEM_BRANCH), "nothing was pushed");
    }

    @Test
    void aLandingBranchMissingFromTheCloneIsNotPushed(@TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        Path seed = dir.resolve("seed");
        String base = rev(seed, "HEAD");
        git(seed, "git", "push", "origin", "main:" + ITEM_BRANCH);
        Path bundle = agentBundle(dir, bare, base, "echo TEST-fix > FIX.md");
        String tip = rev(dir.resolve("agent-ws"), "HEAD");
        PublicationPolicy permit = PublicationPolicy.permitted(tip, NOW, NOW.plusSeconds(60),
                Clock.fixed(NOW, ZoneOffset.UTC)).onExistingBranch(base, null);

        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main",
                dir.resolve("publish"), null)) {
            PublishCycle cycle = new PublishCycle(repo, base, ITEM_BRANCH, List.of(), 10_000_000L, null, outcome,
                    permit, "TEST-absent");
            assertFalse(cycle.handle(bundle), "a landing that cannot be judged is not pushed");
        }

        assertTrue(written().contains("\"cause\":\"BASE_TIP_UNAVAILABLE\""), written());
        assertEquals(base, rev(bare, "refs/heads/" + ITEM_BRANCH), "nothing was pushed");
    }
}
