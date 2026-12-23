package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.AfterEach;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepairGateTest {
    private final PublishCycleTest fixture = new PublishCycleTest();
    @AfterEach void release() { fixture.releasePackHandles(); }
    @Test
    void aFreshReviewPermitGatesTheStoredBundleAgainstNewRestrictions(@TempDir Path dir) throws Exception {
        Path bare = fixture.origin(dir);
        Path seed = dir.resolve("seed");
        String base = fixture.rev(seed, "HEAD");
        fixture.git(seed, "git", "push", "origin", "main:" + PublishCycleTest.ITEM_BRANCH);
        Path bundle = fixture.agentBundle(dir, bare, base, "echo TEST-fix > FIX.md");
        String tip = fixture.rev(dir.resolve("agent-ws"), "HEAD");
        var permit = PublicationPolicy.permitted(tip, PublishCycleTest.NOW, PublishCycleTest.NOW.plusSeconds(60), Clock.fixed(PublishCycleTest.NOW, ZoneOffset.UTC))
                .onExistingBranch(base, null).forReviewFix();
        try (PublishRepo repo = PublishRepo.cloneBranch(bare.toUri().toString(), "main", dir.resolve("publish"), null)) {
            var cycle = new PublishCycle(repo, base, PublishCycleTest.ITEM_BRANCH, List.of("FIX.md"), 10_000_000L, null, fixture.outcome, permit, "main");
            assertFalse(cycle.handle(bundle));
        }
        assertTrue(fixture.written().contains("gate_refused"), fixture.written());
        assertEquals(base, fixture.rev(bare, "refs/heads/" + PublishCycleTest.ITEM_BRANCH));
    }

}
