package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/**
 * One call of the script. The worker's part is played by {@link DrainRequests}. The script has no setting for its
 * directory, so a copy of it runs here with that one line changed.
 */
abstract class DrainScriptCase {

    static final Path SCRIPT = Path.of(System.getProperty("spire.repoRoot"), "deploy/run-worker/spire-drain.sh");

    private static final Path SHELL = Path.of("/bin/sh");

    static final String ITS_DIRECTORY = "\ndir=/tmp/spire-drain\n";

    /** Far longer than any case may take, so a script that never ends fails the test and not the build. */
    private static final long PATIENCE_SECONDS = 60;

    static final String LONG = "50";

    @TempDir
    Path directory;

    @TempDir
    Path scripts;

    DrainRequests worker;

    record Ended(int code, String text) {
    }

    @BeforeEach
    void onlyWhereThereIsAShell() throws IOException {
        assumeTrue(Files.isExecutable(SHELL), "this host has no /bin/sh");
        String script = Files.readString(SCRIPT);
        assertEquals(2, script.split(ITS_DIRECTORY, -1).length, "guards the guard: the script names its directory once");
        Files.writeString(scripts.resolve("spire-drain"), script.replace(ITS_DIRECTORY, "\ndir='" + directory + "'\n"));
        worker = new DrainRequests(directory);
        worker.open();
    }

    private ProcessBuilder call(String... arguments) {
        List<String> command = new ArrayList<>(List.of(SHELL.toString(), scripts.resolve("spire-drain").toString()));
        command.addAll(List.of(arguments));
        return new ProcessBuilder(command).redirectErrorStream(true);
    }

    Process start(String... arguments) throws IOException {
        return call(arguments).start();
    }

    /** Puts a command of this name before the real one, for the next {@link #startWithShadows}. */
    void shadow(String name, String script) throws IOException {
        Path command = scripts.resolve(name);
        Files.writeString(command, script);
        assertTrue(command.toFile().setExecutable(true));
    }

    Process startWithShadows(String... arguments) throws IOException {
        ProcessBuilder script = call(arguments);
        script.environment().merge("PATH", scripts.toString(), (path, first) -> first + ":" + path);
        return script.start();
    }

    static Ended end(Process script) throws Exception {
        boolean hasEnded = script.waitFor(PATIENCE_SECONDS, TimeUnit.SECONDS);
        if (!hasEnded) {
            script.destroyForcibly(); // Not otherwise: on Linux it closes the output, which is read below.
        }
        assertTrue(hasEnded, "the script did not end");
        return new Ended(script.exitValue(), new String(script.getInputStream().readAllBytes()));
    }

    /** The request of a script that was just started. */
    Path taken() throws InterruptedException {
        List<Path> taken = new ArrayList<>();
        BuildSlotsCase.await(() -> {
            taken.addAll(worker.take());
            return !taken.isEmpty();
        });
        return taken.getFirst();
    }

    void assertNothingIsLeft() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(List.of(), files.toList(), "the script did not clean up");
        }
    }
}
