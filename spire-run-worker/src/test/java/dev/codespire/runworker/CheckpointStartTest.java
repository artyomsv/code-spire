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
import dev.codespire.runtime.RuntimeType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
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
    private RuntimeException listFails;
    /** Whether the arm frees disks, and so reads a build from a store. No arm does yet. */
    private boolean drops;
    private final FakeStoredBuilds stored = new FakeStoredBuilds();

    /** An arm that answers the questions a start asks, and nothing else. */
    private PublicationRuntime arm() {
        return (PublicationRuntime) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {PublicationRuntime.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "discoverUnits" -> units();
                    case "type" -> RuntimeType.DOCKER;
                    case "dropsKeptWork" -> drops;
                    case "checkpointReadable" -> answer();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private List<RunHandle> units() {
        if (listFails != null) {
            throw listFails;
        }
        return found ? List.of(new RunHandle(PREVIOUS, "TEST-unit")) : List.of();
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

    /** Thrown, it would end the build with no result. The launch lists the units again and fails with a cause. */
    @Test
    void anArmThatCannotListItsUnitsDecidesNothing() {
        for (RuntimeException failure : List.of(new RuntimeCallFailedException("TEST the list was refused"),
                new IllegalStateException("TEST the client of another arm"))) {
            for (boolean isFreed : List.of(false, true)) {
                listFails = failure;
                drops = isFreed;
                CheckpointStart start = new CheckpointStart(arm(), stored);

                assertFalse(start.isUnanswered(retry()));
                assertFalse(start.gone(retry().requiringCheckpoint()));
                assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
            }
        }
        assertEquals(0, stored.asked);
    }

    /** The text of a client library can hold the address that it called. Its class is enough to look into the fault. */
    @Test
    void theTextOfAFaultThatIsNotTheArmsIsNotLogged() {
        listFails = new IllegalStateException("TEST-address");

        List<Throwable> logged = loggedWhile(() -> new CheckpointStart(arm(), stored).readable(retry()));

        assertEquals(1, logged.size());
        String shown = logged.getFirst().toString();
        assertFalse(shown.contains("TEST-address"), shown);
        assertTrue(shown.contains(IllegalStateException.class.getName()), shown);
    }

    private static List<Throwable> loggedWhile(Runnable work) {
        List<Throwable> thrown = new ArrayList<>();
        Handler listener = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                thrown.add(entry.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger(CheckpointStart.class.getName());
        log.addHandler(listener);
        try {
            work.run();
        } finally {
            log.removeHandler(listener);
        }
        return thrown;
    }

    /** The build would mount the disk, so an object in a store cannot start it, and a silent store cannot stop it. */
    @Test
    void anArmThatKeepsItsDisksStartsNoBuildFromAStore() {
        found = false;
        for (StoreAnswer answer : List.of(StoreAnswer.THERE, StoreAnswer.NO_ANSWER)) {
            stored.answer = answer;
            CheckpointStart start = new CheckpointStart(arm(), stored);

            assertFalse(start.isUnanswered(retry()), answer.name());
            assertTrue(start.gone(retry().requiringCheckpoint()), answer.name());
            assertNull(start.readable(retry()).execution().startFromRunId(), answer.name());
        }
        assertEquals(0, stored.asked);
    }

    @Test
    void aUnitThatIsNotFoundIsNotAskedAbout() {
        found = false;
        readable = true;

        assertTrue(new CheckpointStart(arm(), stored).gone(retry().requiringCheckpoint()));
    }

    @Test
    void aCheckpointInABuildStoreIsReadableWithoutTheDiskOnAnArmThatFreesDisks() {
        drops = true;
        stored.answer = StoreAnswer.THERE;
        found = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertFalse(start.isUnanswered(retry()));
        assertFalse(start.gone(retry().requiringCheckpoint()));
        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
    }

    /** A store that is down holds up no build that starts from a disk. */
    @Test
    void aCheckpointOnTheDiskIsReadableWhateverTheStoreSays() {
        drops = true;
        stored.answer = StoreAnswer.NO_ANSWER;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertFalse(start.isUnanswered(retry()));
        assertFalse(start.gone(retry().requiringCheckpoint()));
        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
        assertEquals(0, stored.asked);
    }

    @Test
    void anObjectThatIsMissingIsGoneUnlessTheDiskStillHasTheBuild() {
        drops = true;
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
        drops = true;
        stored.answer = StoreAnswer.NO_ANSWER;
        stored.pause = java.time.Duration.ZERO;
        found = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertTrue(start.isUnanswered(retry()));
        assertFalse(start.gone(retry().requiringCheckpoint()));
        assertEquals(PREVIOUS, start.readable(retry()).execution().startFromRunId());
    }

    /** Only that arm reads it. Another cause than "gone" would fail the item of a retry, and end every later try of a step. */
    @Test
    void aStoredCheckpointThatAnotherArmHoldsCannotBeReadHere() {
        drops = true;
        found = false;
        stored.isForeign = true;
        for (StoreAnswer answer : List.of(StoreAnswer.THERE, StoreAnswer.NO_ANSWER)) {
            stored.answer = answer;
            CheckpointStart start = new CheckpointStart(arm(), stored);

            assertFalse(start.isUnanswered(retry()), answer.name());
            assertTrue(start.gone(retry().requiringCheckpoint()), answer.name());
            assertNull(start.readable(retry()).execution().startFromRunId(), answer.name());
        }
        assertEquals(0, stored.asked);
    }

    @Test
    void aBuildFromTheBaseAsksNothing() {
        drops = true;
        found = false;
        CheckpointStart start = new CheckpointStart(arm(), stored);

        assertFalse(start.gone(FIRST));
        assertFalse(start.isUnanswered(FIRST));
        assertEquals(FIRST, start.readable(FIRST));
        assertEquals(0, stored.asked);
    }
}
