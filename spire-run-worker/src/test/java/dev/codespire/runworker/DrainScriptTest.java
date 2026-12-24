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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The script that asks for a drain and waits. The worker's files are written by the test. */
class DrainScriptTest {

    private static final Path SHELL = Path.of("/bin/sh");

    /** Far longer than any case may take, so a script that never ends fails the test and not the build. */
    private static final long PATIENCE_SECONDS = 60;

    private static final String LONG = "50";

    @TempDir
    Path directory;

    private record Ended(int code, String text) {
    }

    @BeforeEach
    void onlyWhereThereIsAShell() {
        assumeTrue(Files.isExecutable(SHELL), "this host has no /bin/sh");
    }

    private Process start(String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of(SHELL.toString(),
                Path.of(System.getProperty("spire.repoRoot"), "deploy/run-worker/spire-drain.sh").toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder script = new ProcessBuilder(command).redirectErrorStream(true);
        script.environment().put("SPIRE_DRAIN_DIR", directory.toString());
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

    private void write(String file, String text) throws IOException {
        Files.writeString(directory.resolve(file), text);
    }

    private boolean isAsked() {
        return Files.exists(directory.resolve(WorkerDrain.ASKED));
    }

    @Test
    void itAsksAndEndsWhenTheWorkerIsDrained() throws Exception {
        Process script = start(LONG);
        BuildSlotsCase.await(this::isAsked);
        assertTrue(script.isAlive(), "it did not wait for the worker");

        write(WorkerDrain.SEEN, "");
        write(WorkerDrain.ENDED, "");

        assertEquals(new Ended(0, ""), end(script));
    }

    @Test
    void aReasonIsShownAndIsNoSuccess() throws Exception {
        write(WorkerDrain.SEEN, "");
        write(WorkerDrain.ENDED, "TEST reason\n");

        assertEquals(new Ended(1, "TEST reason\n"), end(start(LONG)));
    }

    /** Kubernetes may call a hook more than once. */
    @Test
    void aSecondCallAfterTheDrainEndsAtOnceAndAsksNothing() throws Exception {
        write(WorkerDrain.ENDED, "");

        assertEquals(0, end(start("0")).code());
        assertTrue(!isAsked());
    }

    @Test
    void itEndsWhenItsTimeIsOver() throws Exception {
        write(WorkerDrain.SEEN, "");

        Ended ended = end(start("1"));

        assertEquals(1, ended.code());
        assertTrue(ended.text().contains("after 1 s"), ended.text());
    }

    /** A worker that hangs, or that has not started, must not hold a stop for the whole time. */
    @Test
    void aWorkerThatDoesNotAnswerIsGivenUp() throws Exception {
        Ended ended = end(start(LONG));

        assertEquals(2, ended.code());
        assertTrue(ended.text().contains("did not answer"), ended.text());
        assertTrue(!isAsked(), "a worker that was only slow would drain later");
    }

    @Test
    void aShortTimeWithoutAnAnswerTakesTheQuestionBackToo() throws Exception {
        Ended ended = end(start("1"));

        assertEquals(2, ended.code(), ended.text());
        assertTrue(!isAsked(), "a worker that was only slow would drain later");
    }

    @Test
    void anythingButANumberOfSecondsIsRefused() throws Exception {
        for (String[] wrong : List.of(new String[0], new String[] { "" }, new String[] { "5m" }, new String[] { "-1" })) {
            assertEquals(64, end(start(wrong)).code(), String.join(" ", wrong));
        }
        assertTrue(!isAsked());
    }
}
