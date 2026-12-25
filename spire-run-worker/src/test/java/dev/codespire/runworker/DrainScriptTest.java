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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The script that asks for a drain and waits. The worker's part is played by {@link DrainRequests}. The script has no
 * setting for its directory, so a copy of it runs here with that one line changed.
 */
class DrainScriptTest {

    static final Path SCRIPT = Path.of(System.getProperty("spire.repoRoot"), "deploy/run-worker/spire-drain.sh");

    private static final Path SHELL = Path.of("/bin/sh");

    private static final String ITS_DIRECTORY = "\ndir=/tmp/spire-drain\n";

    /** Far longer than any case may take, so a script that never ends fails the test and not the build. */
    private static final long PATIENCE_SECONDS = 60;

    private static final String LONG = "50";

    @TempDir
    Path directory;

    @TempDir
    Path scripts;

    private DrainRequests worker;

    private record Ended(int code, String text) {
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

    private Process start(String... arguments) throws IOException {
        return call(arguments).start();
    }

    /** With an {@code mv} that lets the worker take the request first, as when it comes between the script's look and its rename. */
    private Process startAndLoseTheRename(Path tried) throws IOException {
        Path mv = scripts.resolve("mv");
        Files.writeString(mv, """
                #!/bin/sh
                request=${1%/*}
                /bin/mv "$request/ask" "$request/taken"
                /bin/mv "$@" 2>/dev/null
                lost=$?
                echo "$lost" > 'TRIED'
                exit "$lost"
                """.replace("TRIED", tried.toString()));
        assertTrue(mv.toFile().setExecutable(true));
        ProcessBuilder script = call(LONG);
        script.environment().merge("PATH", scripts.toString(), (path, first) -> first + ":" + path);
        return script.start();
    }

    private static Ended end(Process script) throws Exception {
        boolean hasEnded = script.waitFor(PATIENCE_SECONDS, TimeUnit.SECONDS);
        if (!hasEnded) {
            script.destroyForcibly(); // Not otherwise: on Linux it closes the output, which is read below.
        }
        assertTrue(hasEnded, "the script did not end");
        return new Ended(script.exitValue(), new String(script.getInputStream().readAllBytes()));
    }

    /** The request of a script that was just started. */
    private Path taken() throws InterruptedException {
        List<Path> taken = new ArrayList<>();
        BuildSlotsCase.await(() -> {
            taken.addAll(worker.take());
            return !taken.isEmpty();
        });
        return taken.getFirst();
    }

    private void assertNothingIsLeft() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(List.of(), files.toList(), "the script did not clean up");
        }
    }

    @Test
    void itAsksAndEndsWhenTheWorkerIsDrained() throws Exception {
        Process script = start(LONG);
        Path request = taken();
        assertTrue(script.isAlive(), "it did not wait for the answer");

        assertEquals(DrainRequests.Answer.WRITTEN, worker.answer(request, WorkerDrain.DRAINED));

        assertEquals(new Ended(0, ""), end(script));
        assertNothingIsLeft();
    }

    @Test
    void aReasonIsShownAndIsNoSuccess() throws Exception {
        Process script = start(LONG);

        assertEquals(DrainRequests.Answer.WRITTEN, worker.answer(taken(), "TEST reason"));

        assertEquals(new Ended(1, "TEST reason\n"), end(script));
    }

    /** A disk that was full may leave a file with nothing in it. */
    @Test
    void anEmptyAnswerIsNoSuccess() throws Exception {
        Process script = start(LONG);

        assertEquals(DrainRequests.Answer.WRITTEN, worker.answer(taken(), ""));

        assertEquals(1, end(script).code());
    }

    @Test
    void eachCallHearsItsOwnAnswer() throws Exception {
        Process first = start(LONG);
        Path ofTheFirst = taken();
        Process second = start(LONG);
        Path ofTheSecond = taken();

        assertEquals(DrainRequests.Answer.WRITTEN, worker.answer(ofTheFirst, "TEST reason"));
        assertEquals(1, end(first).code());
        assertTrue(second.isAlive(), "it took the answer to another call");

        assertEquals(DrainRequests.Answer.WRITTEN, worker.answer(ofTheSecond, WorkerDrain.DRAINED));
        assertEquals(0, end(second).code());
    }

    @Test
    void itEndsWhenItsTimeIsOver() throws Exception {
        Process script = start("3");
        taken();

        Ended ended = end(script);

        assertEquals(1, ended.code(), ended.text());
        assertTrue(ended.text().contains("after 3 s"), ended.text());
        assertNothingIsLeft();
    }

    /** A worker that hangs, or that has not started, must not hold a stop for the whole time. */
    @Test
    void aWorkerThatDoesNotAnswerIsGivenUp() throws Exception {
        Ended ended = end(start(LONG));

        assertEquals(2, ended.code());
        assertTrue(ended.text().contains("did not answer"), ended.text());
        assertEquals(List.of(), worker.take(), "a worker that was only slow would drain later");
        assertNothingIsLeft();
    }

    /** The worker drains then, so the script must not say that nobody is asked any more. */
    @Test
    void aRequestThatTheWorkerTookInTheLastMomentIsWaitedFor() throws Exception {
        Path tried = scripts.resolve("tried");
        Process script = startAndLoseTheRename(tried);
        BuildSlotsCase.await(() -> Files.exists(tried) && tried.toFile().length() > 0);
        assertEquals("1", Files.readString(tried).strip(), "guards the guard: the script lost the rename");

        try (Stream<Path> requests = Files.list(directory)) {
            assertEquals(DrainRequests.Answer.WRITTEN, worker.answer(requests.findFirst().orElseThrow(), WorkerDrain.DRAINED));
        }

        assertEquals(new Ended(0, ""), end(script));
        assertNothingIsLeft();
    }

    @Test
    void aShortTimeWithoutAnAnswerTakesTheQuestionBackToo() throws Exception {
        Ended ended = end(start("1"));

        assertEquals(2, ended.code(), ended.text());
        assertEquals(List.of(), worker.take(), "a worker that was only slow would drain later");
    }

    /** The start of the worker deletes every request. */
    @Test
    void aWorkerThatStartedAgainIsNotWaitedFor() throws Exception {
        Process script = start(LONG);
        taken();

        worker.open();

        Ended ended = end(script);
        assertEquals(2, ended.code());
        assertTrue(ended.text().contains("started again"), ended.text());
    }

    /** This is how a person ends the wait from another terminal. The drain goes on. */
    @Test
    void aCallThatIsInterruptedCleansUpAndIsNoSuccess() throws Exception {
        Process script = start(LONG);
        taken();

        script.toHandle().destroy(); // Process.destroy closes the output too, which is read below.

        assertEquals(143, end(script).code());
        assertNothingIsLeft();
    }

    /** The worker is not there yet, or could not make its directory. */
    @Test
    void withoutTheDirectoryOfAWorkerItEndsAtOnce() throws Exception {
        Files.delete(directory);

        Ended ended = end(start(LONG));

        Files.createDirectory(directory);
        assertEquals(2, ended.code());
        assertTrue(ended.text().contains("no run worker is ready"), ended.text());
    }

    /** Whoever made the link would read the question and could answer it. */
    @Test
    void aLinkIsNotTheDirectoryOfAWorker() throws Exception {
        Path real = Files.createDirectory(scripts.resolve("TEST-elsewhere"));
        Files.delete(directory);
        Files.createSymbolicLink(directory, real);

        Ended ended = end(start(LONG));

        Files.delete(directory);
        Files.createDirectory(directory);
        assertEquals(2, ended.code());
        assertTrue(ended.text().contains("no run worker is ready"), ended.text());
        try (Stream<Path> files = Files.list(real)) {
            assertEquals(List.of(), files.toList(), "it asked there");
        }
    }

    /** {@code /} is of root. Only root itself cannot see the refusal here. */
    @Test
    void aDirectoryOfAnotherUserIsRefusedWithTheUserToCallItAs() throws Exception {
        assumeTrue(!Files.getOwner(Path.of("/")).equals(Files.getOwner(directory)), "this test runs as root");
        Path script = scripts.resolve("spire-drain");
        Files.writeString(script, Files.readString(SCRIPT).replace(ITS_DIRECTORY, "\ndir=/\n"));

        Ended ended = end(start(LONG));

        assertEquals(2, ended.code());
        assertTrue(ended.text().contains("as the user of the run worker"), ended.text());
    }

    @Test
    void anythingButOneNumberOfSecondsIsRefusedBeforeItAsks() throws Exception {
        for (String[] wrong : List.of(new String[0], new String[] {""}, new String[] {"5m"}, new String[] {"-1"},
                new String[] {"0"}, new String[] {"010"}, new String[] {"100000"}, new String[] {"5", "5"})) {
            assertEquals(64, end(start(wrong)).code(), String.join(" ", wrong));
        }
        assertNothingIsLeft();
    }
}
