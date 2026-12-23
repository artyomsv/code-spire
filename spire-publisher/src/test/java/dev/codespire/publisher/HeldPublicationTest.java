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

/** Real Git refs prove the hold; publisher log wording alone would also pass a push-then-refuse bug. */
class HeldPublicationTest {
    @TempDir Path dir;
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    final OutcomeWriter outcomes = new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8));
    static final Instant NOW = Instant.parse("2026-09-14T12:00:00Z");
    static final String BRANCH = "spire/TEST-held-publication";

    @AfterEach void release() { PublishRepo.releaseAllPackWindows(); }

    @Test void heldCheckpointLeavesTheRemoteUnchanged() throws Exception {
        Fixture f = fixture();
        Path bundle = f.bundle("work.txt", "TEST work");
        String head = git(f.work, "rev-parse", "HEAD");
        // An agent-authored permit-looking file and DONE are not an authorization channel.
        Files.writeString(dir.resolve("permit.json"), "{\"permit\":true,\"head\":\"" + head + "\"}");
        Files.writeString(dir.resolve("DONE"), "publish now");
        try (PublishRepo repo = f.publisher("held")) {
            assertTrue(cycle(repo, f, PublicationPolicy.held(), List.of()).handle(bundle));
        }
        assertEquals("", ref(f.origin, BRANCH), "held work must never reach the real origin");
        assertTrue(output.toString().contains("\"event\":\"checkpoint\""));
        assertTrue(output.toString().contains("\"head\":\"" + head + "\""));
        assertFalse(output.toString().contains("\"event\":\"pushed\""));
    }

    @Test void permittedPublicationSelectsExactlyOneHead() throws Exception {
        Fixture f = fixture();
        Path first = f.bundle("work.txt", "TEST first");
        String firstHead = git(f.work, "rev-parse", "HEAD");
        Path selected = f.bundle("work.txt", "TEST selected");
        String head = git(f.work, "rev-parse", "HEAD");
        Path later = f.bundle("work.txt", "TEST not approved");
        assertNotEquals(firstHead, head);
        try (PublishRepo repo = f.publisher("permitted")) {
            PublishCycle cycle = cycle(repo, f, permit(head, Clock.fixed(NOW, ZoneOffset.UTC)), List.of());
            assertTrue(cycle.handle(first));
            assertEquals("", ref(f.origin, BRANCH), "older checkpoints must not be pushed on the way to the approved one");
            assertTrue(cycle.handle(selected));
            assertEquals(head, ref(f.origin, BRANCH));
            assertTrue(cycle.handle(later));
            assertEquals(head, ref(f.origin, BRANCH), "a newer unapproved checkpoint is also excluded");
            assertTrue(cycle.finish());
        }
    }

    @Test void permittedHeadMissingIsAnExplicitFailure() throws Exception {
        Fixture f = fixture();
        Path bundle = f.bundle("work.txt", "TEST other head");
        try (PublishRepo repo = f.publisher("missing")) {
            PublishCycle cycle = cycle(repo, f, permit("f".repeat(40), Clock.fixed(NOW, ZoneOffset.UTC)), List.of());
            assertTrue(cycle.handle(bundle));
            assertFalse(cycle.finish());
        }
        assertEquals("", ref(f.origin, BRANCH));
        assertTrue(output.toString().contains("PERMITTED_HEAD_UNAVAILABLE"));
    }

    @Test void expiryIsCheckedAtTheWriteBoundary() throws Exception {
        Fixture f = fixture();
        Path bundle = f.bundle("work.txt", "TEST work");
        String head = git(f.work, "rev-parse", "HEAD");
        MutableClock clock = new MutableClock(NOW);
        PublicationPolicy permit = permit(head, clock);
        assertTrue(permit.validNow(), "the permit was valid when the publisher was configured");
        clock.now = NOW.plusSeconds(60);
        try (PublishRepo repo = f.publisher("expired")) {
            assertFalse(cycle(repo, f, permit, List.of()).handle(bundle));
        }
        assertEquals("", ref(f.origin, BRANCH), "expired authority must not write even a previously approved head");
        assertTrue(output.toString().contains("PUBLICATION_PERMIT_EXPIRED"));
    }

    @Test void currentProtectedPathsAreReappliedBeforePublishing() throws Exception {
        Fixture f = fixture();
        Path bundle = f.bundle("work.txt", "TEST work");
        String head = git(f.work, "rev-parse", "HEAD");
        try (PublishRepo repo = f.publisher("held")) {
            assertTrue(cycle(repo, f, PublicationPolicy.held(), List.of()).handle(bundle));
        }
        try (PublishRepo repo = f.publisher("new-policy")) {
            assertFalse(cycle(repo, f, permit(head, Clock.fixed(NOW, ZoneOffset.UTC)), List.of("work.txt")).handle(bundle));
        }
        assertEquals("", ref(f.origin, BRANCH));
        assertTrue(output.toString().contains("gate_refused"));
    }

    @Test void holdStillRunsThePathGate() throws Exception {
        Fixture f = fixture();
        Path bundle = f.bundle("work.txt", "TEST blocked");
        try (PublishRepo repo = f.publisher("held")) {
            assertFalse(cycle(repo, f, PublicationPolicy.held(), List.of("work.txt")).handle(bundle));
        }
        assertEquals("", ref(f.origin, BRANCH));
        assertTrue(output.toString().contains("gate_refused"));
        assertFalse(output.toString().contains("checkpoint"));
    }

    @Test void repeatedPublicationNeedsNoNewBuild() throws Exception {
        Fixture f = fixture();
        Path bundle = f.bundle("work.txt", "TEST work");
        String head = git(f.work, "rev-parse", "HEAD");
        PublicationPolicy permit = permit(head, Clock.fixed(NOW, ZoneOffset.UTC));
        for (String name : List.of("first", "recovered")) {
            try (PublishRepo repo = f.publisher(name)) {
                PublishCycle cycle = cycle(repo, f, permit, List.of());
                assertTrue(cycle.handle(bundle));
                assertTrue(cycle.finish());
            }
            assertEquals(head, ref(f.origin, BRANCH));
        }
        assertEquals("2", git(f.work, "rev-list", "--count", "HEAD"), "one base and one build commit");
    }

    /** The held publisher serves every plan step, and each step's summary travels beside its checkpoint (§6.8). */
    @Test void theHeldPublisherReportsTheStepSummary() throws Exception {
        Fixture f = fixture();
        f.bundle("work.txt", "TEST work");
        Files.writeString(dir.resolve(HandoffFiles.STEP_SUMMARY), "{\"decisions\":[\"TEST-decision\"]}");
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");
        PublisherConfig config = new PublisherConfig(f.origin.toUri().toString(), "main", f.base, BRANCH, List.of(),
                10_000_000L, null, dir, null);

        assertEquals(0, PublisherMain.publish(config, PublicationPolicy.held(), outcomes), output.toString());

        String lines = output.toString(StandardCharsets.UTF_8);
        int checkpoint = lines.indexOf("\"event\":\"checkpoint\"");
        int summary = lines.indexOf("{\"event\":\"step_summary\",\"json\":\"{\\\"decisions\\\":[\\\"TEST-decision\\\"]}\"}");
        assertTrue(checkpoint >= 0, lines);
        assertTrue(summary > checkpoint, "the summary follows the final checkpoint: " + lines);
        assertEquals("", ref(f.origin, BRANCH), "held work must never reach the real origin");
    }

    /** A step that wrote no summary still completes: no line, and no failure (§6.8 "summary_missing"). */
    @Test void aHeldRunWithoutASummaryStillSucceeds() throws Exception {
        Fixture f = fixture();
        f.bundle("work.txt", "TEST work");
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");
        PublisherConfig config = new PublisherConfig(f.origin.toUri().toString(), "main", f.base, BRANCH, List.of(),
                10_000_000L, null, dir, null);

        assertEquals(0, PublisherMain.publish(config, PublicationPolicy.held(), outcomes), output.toString());
        assertFalse(output.toString().contains("step_summary"), output.toString());
        assertFalse(output.toString().contains("handoff_file_refused"), output.toString());
    }

    /** A plan step's checkpoint must extend where the step started (M4 slice 3, A2): a rewritten history is refused. */
    @Test void aHeadThatDoesNotDescendIsRefused() throws Exception {
        Fixture f = fixture();
        f.bundle("work.txt", "TEST the start of the step");
        String start = git(f.work, "rev-parse", "HEAD");
        git(f.work, "reset", "--hard", f.base);
        Path rewritten = f.bundle("work.txt", "TEST a history that left the start behind");
        try (PublishRepo repo = f.publisher("held")) {
            assertFalse(cycle(repo, f, PublicationPolicy.held(null, start), List.of()).handle(rewritten));
        }
        assertTrue(output.toString().contains("START_NOT_DESCENDED"), output.toString());
        assertFalse(output.toString().contains("\"event\":\"checkpoint\""), output.toString());
        assertEquals("", ref(f.origin, BRANCH));
    }

    @Test void aHeadOnTheChainIsACheckpoint() throws Exception {
        Fixture f = fixture();
        f.bundle("work.txt", "TEST step one");
        String start = git(f.work, "rev-parse", "HEAD");
        Path next = f.bundle("work.txt", "TEST step two");
        String head = git(f.work, "rev-parse", "HEAD");
        try (PublishRepo repo = f.publisher("held")) {
            assertTrue(cycle(repo, f, PublicationPolicy.held(null, start), List.of()).handle(next));
        }
        assertTrue(output.toString().contains("\"head\":\"" + head + "\""), output.toString());
        assertFalse(output.toString().contains("START_NOT_DESCENDED"), output.toString());
    }

    /** A plan step whose agent committed nothing (M4 slice 3, §6.7, decision 14): an empty checkpoint at the base. */
    @Test void theHeldPublisherSignalsAnEmptyFirstStep() throws Exception {
        Fixture f = fixture();
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");

        assertEquals(0, PublisherMain.publish(config(f), PublicationPolicy.held().allowingEmpty(), outcomes), output.toString());

        String lines = output.toString(StandardCharsets.UTF_8);
        assertTrue(lines.contains("\"event\":\"checkpoint\",\"head\":\"" + f.base + "\""), lines);
        assertTrue(lines.contains("\"empty\":true"), lines);
        assertFalse(lines.contains("\"event\":\"failed\""), lines);
        assertEquals("", ref(f.origin, BRANCH));
    }

    @Test void aBundleIsNeverEmpty() throws Exception {
        Fixture f = fixture();
        f.bundle("work.txt", "TEST work");
        String head = git(f.work, "rev-parse", "HEAD");
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");

        assertEquals(0, PublisherMain.publish(config(f), PublicationPolicy.held().allowingEmpty(), outcomes), output.toString());

        String lines = output.toString(StandardCharsets.UTF_8);
        assertTrue(lines.contains("\"head\":\"" + head + "\""), lines);
        assertFalse(lines.contains("\"empty\""), lines);
    }

    /**
     * Only a start from the base may be reported empty (amendment 3): a run that started from a checkpoint and wrote no
     * bundle holds nothing, so it keeps today's missing checkpoint and its predecessor keeps the chain.
     */
    @Test void aCheckpointStartWithoutABundleIsNotEmpty() throws Exception {
        Fixture f = fixture();
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");

        PublisherMain.publish(config(f), PublicationPolicy.held(null, f.base).allowingEmpty(), outcomes);

        String lines = output.toString(StandardCharsets.UTF_8);
        assertFalse(lines.contains("\"event\":\"checkpoint\""), lines);
        assertFalse(lines.contains("\"empty\""), lines);
    }

    /** Only a plan step may finish empty (decision 14): every other held build keeps today's missing checkpoint. */
    @Test void anIdleBuildWithoutTheAllowanceStillFails() throws Exception {
        Fixture f = fixture();
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");

        PublisherMain.publish(config(f), PublicationPolicy.held(), outcomes);

        String lines = output.toString(StandardCharsets.UTF_8);
        assertFalse(lines.contains("\"event\":\"checkpoint\""), lines);
        assertFalse(lines.contains("\"empty\""), lines);
    }

    /** An unreadable bundle is still a bundle: the agent committed something, so the run is never reported empty. */
    @Test void anUnreadableBundleIsNotEmpty() throws Exception {
        Fixture f = fixture();
        Files.writeString(dir.resolve("1.bundle"), "TEST not a bundle");
        Files.writeString(dir.resolve(PublisherMain.DONE_SENTINEL), "");

        PublisherMain.publish(config(f), PublicationPolicy.held().allowingEmpty(), outcomes);

        String lines = output.toString(StandardCharsets.UTF_8);
        assertTrue(lines.contains("BUNDLE_UNREADABLE"), lines);
        assertFalse(lines.contains("\"empty\""), lines);
    }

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
                    repo.pushRef(sha, destination, null, expected);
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
        PermittedPublisherMain.observe(config(f), head, f.base, outcomes);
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
                    () -> repo.pushRef(head, BRANCH, null, expected));
            assertEquals(middle, ref(f.origin, BRANCH));
            git(f.origin, "update-ref", "-d", "refs/heads/" + BRANCH);
            assertThrows(dev.codespire.workspace.PushRefusedException.class,
                    () -> repo.pushRef(head, BRANCH, null, expected));
            assertEquals("", ref(f.origin, BRANCH));
        }
    }

    private PublisherConfig config(Fixture f) {
        return new PublisherConfig(f.origin.toUri().toString(), "main", f.base, BRANCH, List.of(), 10_000_000L, null, dir, null);
    }

    private PublicationPolicy permit(String head, Clock clock) {
        return PublicationPolicy.permitted(head, NOW, NOW.plusSeconds(60), clock);
    }

    private PublishCycle cycle(PublishRepo repo, Fixture f, PublicationPolicy policy, List<String> paths) {
        return new PublishCycle(repo, f.base, BRANCH, paths, 10_000_000L, null, outcomes, policy);
    }

    private Fixture fixture() throws Exception {
        Path origin = Files.createDirectory(dir.resolve("origin.git"));
        git(origin, "init", "--bare", "--initial-branch=main");
        Path work = dir.resolve("TEST-work");
        git(dir, "clone", origin.toUri().toString(), work.toString());
        git(work, "config", "user.email", "TEST@example.invalid");
        git(work, "config", "user.name", "TEST fixture");
        Files.writeString(work.resolve("README.md"), "TEST base");
        git(work, "add", ".");
        git(work, "commit", "-m", "TEST base");
        git(work, "push", "origin", "main");
        String base = git(work, "rev-parse", "HEAD");
        git(work, "checkout", "-b", BRANCH);
        return new Fixture(origin, work, base);
    }

    private final class Fixture {
        final Path origin, work;
        final String base;
        int bundles;
        Fixture(Path origin, Path work, String base) { this.origin = origin; this.work = work; this.base = base; }
        Path bundle(String name, String text) throws Exception {
            Files.writeString(work.resolve(name), text);
            git(work, "add", ".");
            git(work, "commit", "-m", "TEST checkpoint");
            Path bundle = dir.resolve(++bundles + ".bundle");
            git(work, "bundle", "create", bundle.toString(), base + "..HEAD");
            return bundle;
        }
        PublishRepo publisher(String name) throws Exception {
            return PublishRepo.cloneBranch(origin.toUri().toString(), "main", dir.resolve(name), null);
        }
    }

    private static String ref(Path repo, String branch) throws Exception {
        Process p = new ProcessBuilder("git", "rev-parse", "--verify", "--quiet", "refs/heads/" + branch)
                .directory(repo.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        return p.waitFor() == 0 ? output : "";
    }

    private static String git(Path cwd, String... args) throws Exception {
        var command = new ProcessBuilder("git");
        command.command().addAll(List.of(args));
        Process p = command.directory(cwd.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertEquals(0, p.waitFor(), output);
        return output;
    }

    private static final class MutableClock extends Clock {
        Instant now;
        MutableClock(Instant now) { this.now = now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
