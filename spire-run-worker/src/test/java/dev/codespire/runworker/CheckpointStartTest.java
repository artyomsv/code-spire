package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.lang.reflect.Proxy;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A unit that is found is not yet a checkpoint that can be read: on an arm whose parked unit is found by a marker
 * alone, the work it kept may be gone. The arm is asked, and its answer decides as a missing unit does.
 */
class CheckpointStartTest {
    private static final String PREVIOUS = "TEST-previous";
    private static final RunCommand.ExecuteWorkRun FIRST = HeldRunLauncherTest.COMMAND;

    private boolean found = true;
    private boolean readable = true;
    private boolean answers = true;

    /** An arm that answers the two questions a start asks, and nothing else. */
    private PublicationRuntime arm() {
        return (PublicationRuntime) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {PublicationRuntime.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "discoverUnits" -> found ? List.of(new RunHandle(PREVIOUS, "TEST-unit")) : List.of();
                    case "checkpointReadable" -> answer();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private boolean answer() {
        if (!answers) {
            throw new RuntimeCallFailedException("TEST the arm could not answer");
        }
        return readable;
    }

    private static RunCommand.ExecuteWorkRun retry() {
        return new RunCommand.ExecuteWorkRun(FIRST.execution().fromCheckpoint(PREVIOUS, HeldRunLauncherTest.HEAD),
                FIRST.work());
    }

    @Test
    void aCheckpointThatIsFoundAndReadableIsKept() {
        CheckpointStart start = new CheckpointStart(arm());

        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
        assertFalse(start.gone(retry().requiringCheckpoint()));
    }

    @Test
    void aRetryWhoseCheckpointTheArmCannotReadStartsFromTheBase() {
        readable = false;

        RunCommand.ExecuteWorkRun started = new CheckpointStart(arm()).readable(retry());

        assertNull(started.execution().startFromRunId());
        assertTrue(started.execution().prompt().endsWith(CheckpointStart.BASE_FALLBACK_NOTE));
    }

    @Test
    void aPlanStepWhoseCheckpointTheArmCannotReadIsGoneAndIsNeverReplaced() {
        readable = false;
        RunCommand.ExecuteWorkRun step = retry().requiringCheckpoint();
        CheckpointStart start = new CheckpointStart(arm());

        assertTrue(start.gone(step));
        assertEquals(PREVIOUS, start.readable(step).execution().startFromRunId());
    }

    /** No answer is not "gone": a retry keeps its checkpoint and a step is not failed for a checkpoint that may be there. */
    @Test
    void anArmThatCannotAnswerDecidesNothing() {
        answers = false;
        CheckpointStart start = new CheckpointStart(arm());

        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
        assertFalse(start.gone(retry().requiringCheckpoint()));
    }

    @Test
    void aUnitThatIsNotFoundIsNotAskedAbout() {
        found = false;
        readable = true;

        assertTrue(new CheckpointStart(arm()).gone(retry().requiringCheckpoint()));
    }

    @Test
    void aBuildFromTheBaseAsksNothing() {
        found = false;
        CheckpointStart start = new CheckpointStart(arm());

        assertFalse(start.gone(FIRST));
        assertEquals(FIRST, start.readable(FIRST));
    }
}
