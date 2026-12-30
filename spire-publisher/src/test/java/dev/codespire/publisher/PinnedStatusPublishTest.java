package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinnedStatusPublishTest extends PublishCycleFixture {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pinnedStatusRepairRequiresTheObservedBranchHead(boolean competingPush, @TempDir Path dir) throws Exception {
        Path bare = origin(dir);
        MergedBase merge = mergedBase(dir, bare);
        String intermediate = rev(merge.ws(), "HEAD");
        Files.writeString(merge.ws().resolve("FEATURE.md"), "TEST updated migration reference\n");
        git(merge.ws(), "git", "commit", "-am", "TEST repair references");
        String tip = rev(merge.ws(), "HEAD");
        Path bundle = merge.bundle(dir);
        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), ITEM_BRANCH,
                dir.resolve("publish"), null)) {
            PublicationPolicy permit = PublicationPolicy.permitted(tip, NOW, NOW.plusSeconds(60), Clock.fixed(NOW, ZoneOffset.UTC))
                    .onExistingBranch(merge.approved(), merge.baseTip()).forReviewFix();
            PublishCycle cycle = new PublishCycle(repo, merge.approved(), ITEM_BRANCH, List.of(), 10_000_000L, null,
                    outcome, permit, "main");
            // Even a fast-forward would violate the permit if the remote advanced after the clone.
            if (competingPush) git(merge.ws(), "git", "push", "origin", intermediate + ":refs/heads/" + ITEM_BRANCH);
            assertEquals(!competingPush, cycle.handle(bundle), written());
            if (!competingPush) assertTrue(cycle.finish(), written());
        }
        assertEquals(competingPush, written().contains("REMOTE_HEAD_MOVED"), written());
        assertEquals(!competingPush, written().contains("\"event\":\"pushed\""), written());
        assertEquals(competingPush ? intermediate : tip, rev(bare, "refs/heads/" + ITEM_BRANCH));
        assertEquals(merge.baseTip(), rev(bare, "refs/heads/main"));
    }
}
