package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.SealedBuildStore;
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
    private final FakeStoredBuilds stored = new FakeStoredBuilds();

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
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
        assertFalse(start.gone(retry().requiringCheckpoint()));
    }

    @Test
    void aRetryWhoseCheckpointTheArmCannotReadStartsFromTheBase() {
        readable = false;

        RunCommand.ExecuteWorkRun started = new CheckpointStart(arm(), stored).readable(retry());

        assertNull(started.execution().startFromRunId());
        assertTrue(started.execution().prompt().endsWith(CheckpointStart.BASE_FALLBACK_NOTE));
    }

    @Test
    void aPlanStepWhoseCheckpointTheArmCannotReadIsGoneAndIsNeverReplaced() {
        readable = false;
        RunCommand.ExecuteWorkRun step = retry().requiringCheckpoint();
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertTrue(start.gone(step));
        assertEquals(PREVIOUS, start.readable(step).execution().startFromRunId());
    }

    /** No answer is not "gone": a retry keeps its checkpoint and a step is not failed for a checkpoint that may be there. */
    @Test
    void anArmThatCannotAnswerDecidesNothing() {
        answers = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
        assertFalse(start.gone(retry().requiringCheckpoint()));
    }

    @Test
    void aUnitThatIsNotFoundIsNotAskedAbout() {
        found = false;
        readable = true;

        assertTrue(new CheckpointStart(arm(), stored).gone(retry().requiringCheckpoint()));
    }

    /** Its disk may be freed already, so the arm is not asked: it would call the build gone. */
    @Test
    void aCheckpointInABuildStoreIsReadableWithoutTheDisk() {
        stored.answer = StoreAnswer.THERE;
        found = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertFalse(start.isUnanswered(retry()));
        assertFalse(start.gone(retry().requiringCheckpoint()));
        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
    }

    /** Everything still reads the disk, so a store that is down holds up no build that starts from it. */
    @Test
    void aCheckpointOnTheDiskIsReadableWhateverTheStoreSays() {
        stored.answer = StoreAnswer.NO_ANSWER;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertFalse(start.isUnanswered(retry()));
        assertFalse(start.gone(retry().requiringCheckpoint()));
        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
        assertEquals(0, stored.asked);
    }

    @Test
    void anObjectThatIsMissingIsGoneUnlessTheDiskStillHasTheBuild() {
        stored.answer = StoreAnswer.MISSING;
        CheckpointStart start = new CheckpointStart(arm(), stored);
        assertFalse(start.gone(retry().requiringCheckpoint()));

        found = false;

        assertTrue(start.gone(retry().requiringCheckpoint()));
        assertNull(start.readable(retry()).execution().startFromRunId());
        SealedBuildStore holder = new SealedBuildStore(FakeStoredBuilds.STORE, 1, "TEST-ciphertext");
        RunCommand.ExecuteWorkRun fromBase = start.readable(retry().withStore(holder).withStartStore(holder));
        assertNull(fromBase.startStore(), "a build from the base reads no store");
        assertEquals(holder, fromBase.store());
    }

    @Test
    void aStoreThatGivesNoAnswerHasNotLostTheCheckpoint() {
        stored.answer = StoreAnswer.NO_ANSWER;
        stored.pause = java.time.Duration.ZERO;
        found = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertTrue(start.isUnanswered(retry()));
        assertFalse(start.gone(retry().requiringCheckpoint()));
        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
    }

    @Test
    void aBuildFromTheBaseAsksNothing() {
        found = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertFalse(start.gone(FIRST));
        assertFalse(start.isUnanswered(FIRST));
        assertEquals(FIRST, start.readable(FIRST));
        assertEquals(0, stored.asked);
    }
}
