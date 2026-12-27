package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When the worker frees the disk of a build that a build store has, with the fakes of {@link WorkRunWorkerTest}. */
class StoredWorkDropTest {
    private final WorkRunWorkerTest base = new WorkRunWorkerTest();
    private final String run = base.command.runId();

    @BeforeEach
    void wire() {
        base.noHeldSecrets();
        base.wire();
    }

    @AfterEach
    void close() {
        base.close();
    }

    @Test
    void recoveryFreesTheDiskOfABuildThatTheStoreHas() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;

        base.worker.recover();

        assertTrue(base.events.contains("drop"));
        assertEquals(List.of(run), base.builds.dropped);
    }

    /** A removal may take minutes, and nothing sends the result of a run that is still in hand. */
    @Test
    void theDiskOfAReadyBuildIsFreedOnceItsReadyIsSent() {
        base.builds.isConfirmed = true;
        base.builds.answer = StoreAnswer.THERE;

        base.execute();

        List<String> order = base.events.stream()
                .filter(List.of("build-result", "preserve", "ack-result", "drop")::contains).toList();
        assertEquals(List.of("build-result", "preserve", "ack-result", "drop"), order);
        assertInstanceOf(RunResult.RunWorkReady.class, base.reported.getLast());
        assertEquals(List.of(run), base.builds.dropped);
    }

    @Test
    void aDiskThatCannotBeFreedNowChangesNothingAboutTheReady() {
        base.builds.isConfirmed = true;
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.dropFails = new RuntimeCallFailedException("TEST cluster refused");

        base.execute();

        assertInstanceOf(RunResult.RunWorkReady.class, base.reported.getLast());
        assertNull(base.terminal);
        assertTrue(base.builds.dropped.isEmpty());
    }

    /** The next worker's sweep frees it. A stopping one asks neither the store nor the cluster. */
    @Test
    void aWorkerThatStopsLeavesTheDiskToTheNextOne() {
        base.builds.isConfirmed = true;
        base.builds.answer = StoreAnswer.THERE;
        base.whenStored = () -> base.worker.registry.stop();

        base.execute();

        assertTrue(base.events.contains("build-result"));
        assertFalse(base.events.contains("drop"));
        assertEquals(0, base.builds.asked);
    }

    @Test
    void aBuildThatIsOnlyOnItsDiskKeepsIt() {
        base.builds.answer = StoreAnswer.THERE;

        base.execute();

        assertFalse(base.events.contains("drop"));
        assertEquals(0, base.builds.asked);
    }

    /** The disk is the last other copy, so a store that lost the object, or says nothing, must not cost it. */
    @Test
    void theDiskStaysUnlessTheStoreSaysNowThatItHasTheBuild() {
        base.builds.owedDrops = List.of(run);
        for (StoreAnswer answer : List.of(StoreAnswer.MISSING, StoreAnswer.NO_ANSWER)) {
            base.builds.answer = answer;

            base.worker.recover();

            assertFalse(base.events.contains("drop"), answer.name());
        }
    }

    /** Each pass comes after five seconds, and an arm that removes nothing has nothing to ask for. */
    @Test
    void anArmThatRemovesNoDiskAsksNoStore() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.canDrop = false;

        base.worker.recover();

        assertEquals(0, base.builds.asked);
        assertFalse(base.events.contains("drop"));
    }

    /** The gate had a link that writes the object, for as long as the arm lets it run. */
    @Test
    void theRuleIsToldHowLongAGateMayRun() {
        base.builds.owedDrops = List.of(run);
        base.runtime.publishWindow = Duration.ofSeconds(4321);

        base.worker.recover();

        assertEquals(Duration.ofSeconds(4321), base.builds.gateLife);
    }

    /** Each disk may cost the read of a whole object, and a stopping worker has no time for the next one. */
    @Test
    void aWorkerThatStopsDuringAPassBeginsWithNoFurtherDisk() {
        base.builds.owedDrops = List.of(run, "TEST-second");
        base.builds.answer = StoreAnswer.THERE;
        base.builds.whenDropped = () -> base.worker.registry.stop();

        base.worker.recover();

        assertEquals(List.of(run), base.builds.dropped);
    }

    /** The recovery of other builds waits for this pass. */
    @Test
    void aPassThatIsOverItsTimeBeginsWithNoFurtherDisk() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;
        base.builds.passLimit = Duration.ZERO;

        base.worker.recover();

        assertEquals(0, base.builds.asked);
        assertEquals(List.of(), base.builds.dropped);
    }

    /** Each question of a store that hangs costs many seconds, and the next pass comes anyway. */
    @Test
    void aSilentStoreIsNotAskedForItsOtherBuildsInOnePass() {
        base.builds.isConfirmed = true;
        base.builds.owedDrops = List.of(run, run, run);
        base.builds.answer = StoreAnswer.NO_ANSWER;

        base.worker.recover();

        assertEquals(2, base.builds.asked, "once for the first build, and once whether the store answers at all");
    }

    /** A store that lost one object still has the others. */
    @Test
    void aStoreThatAnswersIsAskedForEachBuild() {
        base.builds.isConfirmed = true;
        base.builds.owedDrops = List.of(run, run, run);
        base.builds.answer = StoreAnswer.MISSING;

        base.worker.recover();

        assertEquals(4, base.builds.asked);
    }

    @Test
    void aDiskThatWasNotFreedStaysOwed() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.drops = false;

        base.worker.recover();

        assertTrue(base.events.contains("drop"));
        assertTrue(base.builds.dropped.isEmpty());
    }

    /** A store that hangs would otherwise hold up every removal that is owed. */
    @Test
    void aRemovalThatIsOwedComesBeforeTheStoreIsAsked() {
        base.terminal = new RunResult.RunFailed(run, "CANCELLED", "TEST superseded", false, null, List.of());
        base.state = "finished";
        base.awaiting = List.of(new WorkRunStore.Held(base.command, null, "TEST-unit", "finished", base.ready, base.terminal,
                null, Instant.now()));
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;

        base.worker.recover();

        int released = base.events.indexOf("released");
        assertTrue(released >= 0 && released < base.events.indexOf("drop"), base.events.toString());
    }

    /** One disk that the cluster keeps must not keep the disks of all other builds. */
    @Test
    void aDiskThatCannotBeFreedDoesNotStopThePass() {
        base.builds.owedDrops = List.of(run, run);
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.dropFails = new RuntimeCallFailedException("TEST cluster refused");

        String logged = LoggedText.of(WorkRunWorker.class, base.worker::recover);

        assertEquals(2, base.events.stream().filter("drop"::equals).count(), base.events.toString());
        assertTrue(logged.contains("still on the disk"), logged);
        assertFalse(logged.contains("TEST cluster refused"), logged);
    }

    @Test
    void anArmThatRemovesNoDiskIsNotAskedForANewBuildEither() {
        base.builds.isConfirmed = true;
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.canDrop = false;

        base.execute();

        assertTrue(base.events.contains("build-result"));
        assertEquals(0, base.builds.asked);
        assertFalse(base.events.contains("drop"));
    }
}
