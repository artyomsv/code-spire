package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import org.junit.jupiter.api.AfterEach;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

abstract class PublishCycleFixture {
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();

    final OutcomeWriter outcome =
            new OutcomeWriter(new PrintStream(captured, true, StandardCharsets.UTF_8));

    @AfterEach
    void releasePackHandles() {
        PublishRepo.releaseAllPackWindows();
    }

    String written() {
        return captured.toString(StandardCharsets.UTF_8);
    }

    void git(Path cwd, String... argv) throws Exception {
        Process process = new ProcessBuilder(argv).directory(cwd.toFile()).inheritIO().start();
        assertEquals(0, process.waitFor(), String.join(" ", argv));
    }

    /**
     * The sha a ref points at, or empty when it does not exist.
     *
     * <p>Reads the EXIT CODE rather than the output. git rev-parse prints a diagnostic to stderr
     * and exits non-zero for a missing ref, so returning its output made "the branch must not
     * exist" assertions compare against an error message instead of an empty string — they failed
     * while the behaviour under test was correct.
     */
    String rev(Path repo, String ref) throws Exception {
        Process process = new ProcessBuilder("git", "rev-parse", "--verify", "--quiet", ref)
                .directory(repo.toFile()).redirectErrorStream(true).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        return process.waitFor() == 0 ? out : "";
    }

    Path origin(Path dir) throws Exception {
        Path bare = dir.resolve("origin.git");
        Files.createDirectories(bare);
        git(bare, "git", "init", "--bare", "--initial-branch=main");
        Path seed = dir.resolve("seed");
        Files.createDirectories(seed);
        git(seed, "git", "clone", bare.toUri().toString(), ".");
        git(seed, "git", "config", "user.email", "t@t");
        git(seed, "git", "config", "user.name", "t");
        Files.writeString(seed.resolve("README.md"), "hello\n");
        Files.createDirectories(seed.resolve(".github/workflows"));
        Files.writeString(seed.resolve(".github/workflows/ci.yml"), "on: push\n");
        git(seed, "git", "add", "-A");
        git(seed, "git", "commit", "-m", "base");
        git(seed, "git", "push", "origin", "main");
        return bare;
    }

    /** Stands in for the agent container: its own clone, its own commit, its own bundle. */
    Path agentBundle(Path dir, Path bare, String base, String script) throws Exception {
        Path ws = dir.resolve("agent-ws");
        git(dir, "git", "clone", bare.toUri().toString(), ws.toString());
        git(ws, "git", "config", "user.email", "bot@spire");
        git(ws, "git", "config", "user.name", "spire-bot");
        git(ws, "git", "checkout", "-b", "spire/run_1");
        Process process = new ProcessBuilder("sh", "-c", script).directory(ws.toFile()).inheritIO().start();
        assertEquals(0, process.waitFor(), script);
        git(ws, "git", "add", "-A");
        git(ws, "git", "commit", "-m", "agent work");
        Path bundle = dir.resolve("1.bundle");
        git(ws, "git", "bundle", "create", bundle.toString(), base + "..HEAD");
        return bundle;
    }

    static final String ITEM_BRANCH = "spire/work-TEST";

    static final Instant NOW = Instant.parse("2026-10-22T12:00:00Z");

    /**
     * A land fix: the item branch already exists on the origin at the approved head, which is {@code base} here,
     * and its pull request targets main.
     */
    PublishCycle landFix(PublishRepo repo, String base, String tip, String mergedBaseTip) {
        PublicationPolicy permit = PublicationPolicy.permitted(tip, NOW, NOW.plusSeconds(60),
                Clock.fixed(NOW, ZoneOffset.UTC)).onExistingBranch(base, mergedBaseTip);
        return new PublishCycle(repo, base, ITEM_BRANCH, List.of(), 10_000_000L, null, outcome, permit, "main");
    }

    /** A land fix's item branch at its approved head, a base that then edits the workflow, and the agent's merge. */
    record MergedBase(String approved, String baseTip, Path ws) {
        Path bundle(Path dir) throws Exception {
            Path bundle = dir.resolve("1.bundle");
            Process p = new ProcessBuilder("git", "bundle", "create", bundle.toString(), approved + "..HEAD")
                    .directory(ws.toFile()).inheritIO().start();
            assertEquals(0, p.waitFor(), "git bundle create");
            return bundle;
        }
    }

    MergedBase mergedBase(Path dir, Path bare) throws Exception {
        Path seed = dir.resolve("seed");
        git(seed, "git", "checkout", "-q", "-b", ITEM_BRANCH);
        Files.writeString(seed.resolve("FEATURE.md"), "TEST feature\n");
        git(seed, "git", "add", "-A");
        git(seed, "git", "commit", "-m", "TEST approved head");
        git(seed, "git", "push", "origin", ITEM_BRANCH);
        String approved = rev(seed, "HEAD");
        git(seed, "git", "checkout", "-q", "main");
        Files.writeString(seed.resolve(".github/workflows/ci.yml"), "on: TEST-push\n");
        git(seed, "git", "commit", "-am", "TEST base edits the workflow");
        git(seed, "git", "push", "origin", "main");
        String baseTip = rev(seed, "HEAD");

        Path ws = dir.resolve("agent-ws");
        git(dir, "git", "clone", "--branch", ITEM_BRANCH, bare.toUri().toString(), ws.toString());
        git(ws, "git", "config", "user.email", "TEST@factory.invalid");
        git(ws, "git", "config", "user.name", "TEST");
        git(ws, "git", "merge", "--no-ff", "--no-edit", "origin/main");
        return new MergedBase(approved, baseTip, ws);
    }
}
