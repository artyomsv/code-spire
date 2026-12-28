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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RepairLeaseTest extends HeldPublisherFixture {
    @Test void gatedRepairRetriesTheSameBundleAndReportsOnlyTheRealPush() throws Exception {
        Fixture f = fixture();
        git(f.work, "push", "origin", BRANCH);
        Path bundle = f.bundle("work.txt", "TEST change");
        String head = git(f.work, "rev-parse", "HEAD");
        var clock = new MutableClock(NOW);
        var policy = permit(head, clock).onExistingBranch(f.base, null).forReviewFix();
        try (PublishRepo repo = f.publisher("repair")) {
            var remote = new ReviewPush.Remote() {
                int writes;
                public java.util.Optional<String> read(String destination) throws org.eclipse.jgit.api.errors.GitAPIException {
                    return repo.remoteHead(destination, null);
                }
                public void write(String sha, String destination, String expected) throws org.eclipse.jgit.api.errors.GitAPIException {
                    assertEquals(head, sha);
                    assertEquals(BRANCH, destination);
                    assertEquals(f.base, expected);
                    if (++writes == 1) throw new dev.codespire.workspace.PushRefusedException(
                            dev.codespire.workspace.PushRefusedException.Category.INTERNAL);
                    repo.pushRef(new PublishRepo.LeasedUpdate(sha, destination, expected), null);
                }
            };
            PublishCycle cycle = cycle(repo, f, policy, List.of()).withRemote(remote,
                    millis -> clock.now = clock.now.plusMillis(millis));
            assertTrue(cycle.handle(bundle));
            assertTrue(cycle.handle(bundle));
            assertTrue(cycle.finish());
            assertEquals(2, remote.writes);
            assertEquals(NOW.plusSeconds(1), clock.now);
            assertEquals(head, ref(f.origin, BRANCH));
            assertEquals(1, output.toString().lines().count());
            assertTrue(output.toString().contains("pushed"));
        }
        output.reset();
        PermittedPublisherMain.observe(config(f), new PermittedPublisherMain.Heads(head, f.base), outcomes);
        assertTrue(output.toString().contains("pushed"));
    }

    @Test void evenAFastForwardIsRejectedIfTheLeaseChangedAfterReading() throws Exception {
        Fixture f = fixture();
        git(f.work, "push", "origin", BRANCH);
        f.bundle("work.txt", "TEST intervening head");
        String middle = git(f.work, "rev-parse", "HEAD");
        Path bundle = f.bundle("work.txt", "TEST approved");
        try (PublishRepo repo = f.publisher("race")) {
            String head = repo.fetchBundle(bundle, 10_000_000L);
            String expected = repo.remoteHead(BRANCH, null).orElseThrow();
            git(f.work, "push", "origin", middle + ":refs/heads/" + BRANCH);
            assertThrows(dev.codespire.workspace.PushRefusedException.class,
                    () -> repo.pushRef(new PublishRepo.LeasedUpdate(head, BRANCH, expected), null));
            assertEquals(middle, ref(f.origin, BRANCH));
            git(f.origin, "update-ref", "-d", "refs/heads/" + BRANCH);
            assertThrows(dev.codespire.workspace.PushRefusedException.class,
                    () -> repo.pushRef(new PublishRepo.LeasedUpdate(head, BRANCH, expected), null));
            assertEquals("", ref(f.origin, BRANCH));
        }
    }


    @Test void cloneFailureIsKnownToPrecedePublication() throws Exception {
        var f = fixture();
        var missing = new Fixture(dir.resolve("missing.git"), f.work, f.base);
        assertEquals(1, PublisherMain.publish(config(missing), permit(f.base, Clock.fixed(NOW, ZoneOffset.UTC)), outcomes));
        assertTrue(output.toString().contains("CLONE_FAILED"));
    }
}
