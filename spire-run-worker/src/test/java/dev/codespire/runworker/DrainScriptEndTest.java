package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The script ends while the worker writes its answer (artyomsv/code-spire#679). An answer counts as told once it is there, and
 * then this worker takes no permit any more. So the script either hears it, or takes the place away where it would be written.
 */
class DrainScriptEndTest extends DrainScriptCase {

    /** An {@code mv} that lets the worker answer first, as when it comes between the script's last look and its rename. */
    private void theWorkerAnswersBeforeTheRename(String answer) throws IOException {
        shadow("mv", """
                #!/bin/sh
                [ -d "$1" ] && echo 'ANSWER' > "$1/answer"
                exec /bin/mv "$@"
                """.replace("ANSWER", answer));
    }

    @Test
    void anAnswerInTheLastMomentIsHeard() throws Exception {
        theWorkerAnswersBeforeTheRename(WorkerDrain.DRAINED);
        Process script = startWithShadows("3");
        taken();

        assertEquals(new Ended(0, ""), end(script));
        assertNothingIsLeft();
    }

    /** A signal can come at any moment. A directory that is only being deleted would still take an answer. */
    @Test
    void aCallThatIsInterruptedTakesNoAnswerWhileItCleansUp() throws Exception {
        Path seen = scripts.resolve("seen");
        shadow("rm", """
                #!/bin/sh
                if [ -e "$2" ]; then echo there; else echo gone; fi > 'SEEN'
                exec /bin/rm "$@"
                """.replace("SEEN", seen.toString()));
        Process script = startWithShadows(LONG);
        taken();

        script.toHandle().destroy(); // Process.destroy closes the output too, which is read below.

        assertEquals(143, end(script).code());
        assertEquals("gone", Files.readString(seen).strip(), "the worker finds the place where it writes its answer");
        assertNothingIsLeft();
    }

    /** The worker takes no permit any more. Whoever ended the call would leave it so, and every delivery would wait. */
    @Test
    void aCallThatIsInterruptedAsTheWorkerFinishesSaysThatItHasDrained() throws Exception {
        theWorkerAnswersBeforeTheRename(WorkerDrain.DRAINED);
        Process script = startWithShadows(LONG);
        taken();

        script.toHandle().destroy();

        assertEquals(new Ended(0, "the run worker has drained: nothing is left\n"), end(script));
        assertNothingIsLeft();
    }

    /** The answer was read, and the script only cleans up. */
    @Test
    void aSignalDuringTheCleanUpDoesNotReplaceTheAnswer() throws Exception {
        Path cleansUp = scripts.resolve("cleans-up");
        shadow("rm", """
                #!/bin/sh
                touch 'BEGUN'
                sleep 2
                exec /bin/rm "$@"
                """.replace("BEGUN", cleansUp.toString()));
        Process script = startWithShadows(LONG);
        worker.answer(taken(), WorkerDrain.DRAINED);
        BuildSlotsCase.await(() -> Files.exists(cleansUp));

        script.toHandle().destroy();

        assertEquals(new Ended(0, ""), end(script));
        assertNothingIsLeft();
    }

    @Test
    void aCallThatIsInterruptedHearsNoSuccessInAnotherAnswer() throws Exception {
        theWorkerAnswersBeforeTheRename("TEST the worker cannot go on");
        Process script = startWithShadows(LONG);
        taken();

        script.toHandle().destroy();

        assertEquals(143, end(script).code());
        assertNothingIsLeft();
    }

    /** The {@code rm} does nothing, as when the script is killed before it. */
    @Test
    void theQuestionOfACallThatIsOverIsNotTaken() throws Exception {
        shadow("rm", """
                #!/bin/sh
                exit 0
                """);
        Process script = startWithShadows(LONG);
        BuildSlotsCase.await(this::isAsked);

        script.toHandle().destroy();

        assertEquals(143, end(script).code());
        assertEquals(List.of(), worker.take(), "nobody waits for this drain, and it cannot be taken back");
        new DrainRequests(directory).open();
        assertNothingIsLeft(); // The next process of the container deletes it.
    }

    private boolean isAsked() {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.anyMatch(file -> file.endsWith(DrainRequests.ASK));
        } catch (IOException unread) {
            throw new UncheckedIOException(unread);
        }
    }
}
