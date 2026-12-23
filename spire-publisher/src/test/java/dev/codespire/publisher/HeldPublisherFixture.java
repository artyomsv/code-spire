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
abstract class HeldPublisherFixture {
    @TempDir Path dir;
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    final OutcomeWriter outcomes = new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8));
    static final Instant NOW = Instant.parse("2026-09-14T12:00:00Z");
    static final String BRANCH = "spire/TEST-held-publication";

    @AfterEach void release() { PublishRepo.releaseAllPackWindows(); }

    PublisherConfig config(Fixture f) {
        return new PublisherConfig(f.origin.toUri().toString(), "main", f.base, BRANCH, List.of(), 10_000_000L, null, dir, null);
    }

    PublicationPolicy permit(String head, Clock clock) {
        return PublicationPolicy.permitted(head, NOW, NOW.plusSeconds(60), clock);
    }

    PublishCycle cycle(PublishRepo repo, Fixture f, PublicationPolicy policy, List<String> paths) {
        return new PublishCycle(repo, f.base, BRANCH, paths, 10_000_000L, null, outcomes, policy);
    }

    Fixture fixture() throws Exception {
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

    final class Fixture {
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

    static String ref(Path repo, String branch) throws Exception {
        Process p = new ProcessBuilder("git", "rev-parse", "--verify", "--quiet", "refs/heads/" + branch)
                .directory(repo.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        return p.waitFor() == 0 ? output : "";
    }

    static String git(Path cwd, String... args) throws Exception {
        var command = new ProcessBuilder("git");
        command.command().addAll(List.of(args));
        Process p = command.directory(cwd.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertEquals(0, p.waitFor(), output);
        return output;
    }

    static final class MutableClock extends Clock {
        Instant now;
        MutableClock(Instant now) { this.now = now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
