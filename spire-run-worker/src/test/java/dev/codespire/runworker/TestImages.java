package dev.codespire.runworker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The four images the M0 walking-skeleton test needs, built once per JVM through the docker CLI.
 *
 * <p>The CLI rather than docker-java, deliberately: the test only builds, runs, inspects and execs,
 * and every host that has the daemon has the CLI. The publisher image is built from the module's
 * own Dockerfile against the installed distribution ({@code :spire-publisher:installDist}, a task
 * dependency of this module's tests), under the exact tag {@code RunUnitBuilder} names — so what
 * the test exercises is the image a deployment would run.
 */
final class TestImages {

    /** What RunUnitBuilder names. Built here from spire-publisher/Dockerfile. */
    static final String PUBLISHER = "spire-publisher:latest";

    /** What the worker names by default (spire.run.egress.image). Built here from deploy/egress. */
    static final String EGRESS_PROXY = "spire-egress-proxy:latest";

    /** alpine + git + the reference entrypoint: a shell script stands in for the model. */
    static final String AGENT = "spire-test-agent:m0";

    /** A smart-HTTP git remote behind basic auth, seeded with one commit. */
    static final String ORIGIN = "spire-test-origin:m0";

    private static boolean built;

    private TestImages() {
    }

    static Path repoRoot() {
        String root = System.getProperty("spire.repoRoot");
        if (root == null || root.isBlank()) {
            throw new IllegalStateException("spire.repoRoot is unset — see spire-run-worker/build.gradle.kts");
        }
        return Path.of(root);
    }

    static synchronized void buildAll() throws IOException {
        if (built) {
            return;
        }
        Path root = repoRoot();
        Path testDocker = root.resolve("spire-run-worker/src/test/docker");

        docker("build", "-q", "-t", PUBLISHER, root.resolve("spire-publisher").toString());
        // The worker's default egress mode is report, so every unit these tests run puts its agent behind the
        // proxy: the image a deployment builds with deploy/egress/build.sh, under the tag the worker names.
        docker("build", "-q", "-t", EGRESS_PROXY, root.resolve("deploy/egress").toString());

        try (BuildContext context = BuildContext.named("spire-m0-agent-")) {
            Files.copy(testDocker.resolve("agent/Dockerfile"), context.file("Dockerfile"));
            copyAsLf(root.resolve("deploy/agent/spire-agent-entrypoint.sh"),
                    context.file("spire-agent-entrypoint.sh"));
            context.build(AGENT);
        }

        buildOrigin();

        built = true;
    }

    /** The git remote alone, for a test that needs no other image from here. */
    static void buildOrigin() throws IOException {
        Path origin = repoRoot().resolve("spire-run-worker/src/test/docker/origin");
        try (BuildContext context = BuildContext.named("spire-m0-origin-")) {
            Files.copy(origin.resolve("Dockerfile"), context.file("Dockerfile"));
            Files.copy(origin.resolve("nginx.conf"), context.file("nginx.conf"));
            copyAsLf(origin.resolve("entrypoint.sh"), context.file("entrypoint.sh"));
            context.build(ORIGIN);
        }
    }

    /** The files of one image build, in a temporary directory that is deleted after the build, also when it failed. */
    private record BuildContext(Path directory) implements AutoCloseable {

        static BuildContext named(String prefix) throws IOException {
            return new BuildContext(Files.createTempDirectory(prefix));
        }

        Path file(String name) {
            return directory.resolve(name);
        }

        void build(String tag) {
            docker("build", "-q", "-t", tag, directory.toString());
        }

        /** The directory is flat: only {@link #file} puts anything there. */
        @Override
        public void close() throws IOException {
            try (Stream<Path> files = Files.list(directory)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
            Files.delete(directory);
        }
    }

    /** A shell script with a CRLF shebang does not run; a Windows checkout can produce one. */
    private static void copyAsLf(Path from, Path to) throws IOException {
        Files.writeString(to, Files.readString(from, StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }

    /** Runs the docker CLI; returns trimmed stdout; throws with stderr on a non-zero exit. */
    /**
     * Removes any unit left from a previous execution of a test whose run is MEANT to fail.
     *
     * <p>A failed unit stays behind on purpose — its containers and volumes carry the run id so the
     * orphan watchdog can reach them and an operator can read the log. The workspace volume
     * therefore survives into the next execution, where the clone meets a directory that is not
     * empty and the run fails for a reason that has nothing to do with the test.
     *
     * <p>Measured twice. A new failure-detail test passed on its first run and failed on the next
     * with {@code JGitInternalException: Destination path "workspace" already exists}. And
     * {@code aRunNamingTheTrunkNeverMovesIt} had been passing on exactly that artefact — the trunk
     * really was untouched, but because a dirty workspace stopped the clone, not because any guard
     * fired.
     *
     * <p>Call it BEFORE the run, never after: a failing assertion must not be able to skip it and
     * leave the next execution to inherit the same problem.
     */
    static void clearUnit(String runId) {
        String filter = "label=dev.codespire.runId=" + runId;
        for (String container : docker("ps", "-aq", "--filter", filter).split("\\s+")) {
            if (!container.isBlank()) {
                docker("rm", "-f", container);
            }
        }
        for (String volume : docker("volume", "ls", "-q", "--filter", filter).split("\\s+")) {
            if (!volume.isBlank()) {
                docker("volume", "rm", "-f", volume);
            }
        }
        // A unit behind its egress proxy also leaves its internal network, removable once its containers are gone.
        for (String network : docker("network", "ls", "-q", "--filter", filter).split("\\s+")) {
            if (!network.isBlank()) {
                docker("network", "rm", network);
            }
        }
    }

    static String docker(String... args) {
        List<String> argv = new ArrayList<>();
        argv.add("docker");
        argv.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(argv).start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(15, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IllegalStateException("docker " + String.join(" ", args) + " did not finish");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("docker " + String.join(" ", args) + " exited "
                        + process.exitValue() + ": " + err.strip());
            }
            return out.strip();
        } catch (IOException e) {
            throw new IllegalStateException("docker " + String.join(" ", args) + " could not start", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted running docker " + String.join(" ", args), e);
        }
    }

    /** Exit code only, for probes that are allowed to fail. */
    static int dockerStatus(String... args) {
        List<String> argv = new ArrayList<>();
        argv.add("docker");
        argv.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(argv).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor();
        } catch (IOException e) {
            throw new IllegalStateException("docker " + String.join(" ", args) + " could not start", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }
}
