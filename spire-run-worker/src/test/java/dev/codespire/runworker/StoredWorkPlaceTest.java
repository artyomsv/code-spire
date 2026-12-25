package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which hosts can read a finished build, as the worker says it in the ready. */
class StoredWorkPlaceTest {

    private static final RunResult.RunWorkReady READY = new WorkRunWorkerTest().ready;

    private static final String HERE = "docker:TEST-here";

    private final HeldBuildArm arm = new HeldBuildArm(new ArrayList<>(), new ArrayList<>());

    private final FakeStoredBuilds stored = new FakeStoredBuilds();

    private final WorkRunWorker worker = new WorkRunWorker();

    @BeforeEach
    void wire() {
        worker.stored = stored;
        worker.host = TestHosts.of(arm, "TEST-here");
    }

    private HeldIn placeOf(RunResult.RunWorkReady ready) {
        return assertInstanceOf(RunResult.RunWorkReady.class, new StoredWork(worker).placed(ready)).heldIn();
    }

    @Test
    void aBuildOnTheDiskIsReadByThisHost() {
        assertEquals(HeldIn.disk(null).at(HERE), placeOf(READY));
    }

    @Test
    void theReasonWhyItIsOnTheDiskStays() {
        assertEquals(HeldIn.disk("unreachable").at(HERE), placeOf(READY.withHeldIn(HeldIn.disk("unreachable"))));
    }

    @Test
    void aStoredBuildIsReadByEachHostOfAnArmThatLeavesNothingHere() {
        stored.isConfirmed = true;
        arm.isUnitKept = false;

        assertEquals(HeldIn.store(FakeStoredBuilds.STORE).at("docker"), placeOf(READY));
    }

    /** A cluster keeps the anchor of the unit in its own namespace. */
    @Test
    void aStoredBuildWhoseUnitStaysIsReadByThisHost() {
        stored.isConfirmed = true;
        arm.isUnitKept = true;

        assertEquals(HeldIn.store(FakeStoredBuilds.STORE).at(HERE), placeOf(READY));
    }

    @Test
    void aStepThatCommittedNothingHasNoPlace() {
        assertNull(placeOf(READY.withEmpty(true)));
    }

    @Test
    void anotherResultIsLeftAlone() {
        RunResult failed = new RunResult.RunFailed("TEST-run", "TEST", "TEST", false, null, List.of());

        assertSame(failed, new StoredWork(worker).placed(failed));
    }
}
