package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The object of a build in the tables: named with the claim, and owed until it is deleted. */
@QuarkusTest
class HeldObjectsTest extends HeldObjectCase {

    @Inject
    RunRuntime arm;

    @Test
    void theClaimNamesTheObjectBeforeAnythingExists() {
        UUID store = knownStore();
        RunCommand.ExecuteWorkRun build = command(store);

        assertTrue(runs.claim(build).isClaimed());

        HeldObject object = objects.find(build.runId()).orElseThrow();
        assertEquals(store, object.storeId());
        assertEquals(HeldObjectName.of(build.runId()), object.name());
        assertTrue(objects.confirmed(build.runId()).isEmpty(), "nothing was uploaded");
        assertFalse(object.dataKey().isBlank());
        assertFalse(object.toString().contains(object.dataKey()));
    }

    @Test
    void eachBuildHasItsOwnKeyAndItIsEncryptedInTheTable() throws SQLException {
        UUID store = knownStore();
        String first = ready(store).runId();
        String second = ready(store).runId();
        String key = objects.find(first).orElseThrow().dataKey();

        assertNotEquals(key, objects.find(second).orElseThrow().dataKey());
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT data_key FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, first);
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                assertFalse(new String(row.getBytes(1), StandardCharsets.ISO_8859_1).contains(key));
            }
        }
    }

    @Test
    void aBuildInAStoreBelongsToTheArmThatHoldsIt() throws SQLException {
        String build = ready(knownStore()).runId();
        RuntimeType other = arm.type() == RuntimeType.DOCKER ? RuntimeType.KUBERNETES : RuntimeType.DOCKER;
        assertFalse(objects.isOfAnotherArm(build, other), "no store has it");

        execute("UPDATE runworker.work_run SET stored_at=now(),stored_bytes=1 WHERE run_id=?", build);

        assertTrue(objects.isOfAnotherArm(build, other));
        assertFalse(objects.isOfAnotherArm(build, arm.type()));
    }

    /** Every command of an orchestrator from before this change. */
    @Test
    void aCommandWithoutAStoreMeansTheDisk() {
        RunCommand.ExecuteWorkRun build = command(null);

        assertTrue(runs.claim(build).isClaimed());

        assertTrue(objects.find(build.runId()).isEmpty());
    }

    @Test
    void aStoreThatThisWorkerDoesNotKnowGetsNoObject() {
        RunCommand.ExecuteWorkRun build = command(newId());

        assertTrue(runs.claim(build).isClaimed(), "the build itself goes on");

        assertTrue(objects.find(build.runId()).isEmpty());
    }

    /** A command that was sent before the delete, and the worker had no keys to upload with. */
    @Test
    void aDeletedStoreGetsNoObject() {
        UUID store = knownStore();
        stores.apply(new BuildStoresCurrent(List.of(), List.of(store)));
        RunCommand.ExecuteWorkRun build = command(store);

        assertTrue(runs.claim(build).isClaimed());

        assertTrue(objects.find(build.runId()).isEmpty());
    }

    /** Asking the store needs no key of the build, so a build with an unreadable one is still found where it is. */
    @Test
    void thePlaceOfABuildIsReadWithoutItsKey() throws SQLException {
        UUID store = knownStore();
        String build = stored(store).runId();
        execute("UPDATE runworker.work_run SET data_key='TEST-unreadable'::bytea WHERE run_id=?", build);

        assertEquals(new HeldObject.Place(store, HeldObjectName.of(build)), objects.confirmed(build).orElseThrow());
    }

    @Test
    void onlyAConfirmedBuildThatWaitsIsRemovedFromTheDisk() throws SQLException {
        UUID store = knownStore();
        String onDisk = ready(store).runId();
        String inStore = stored(store).runId();
        String ended = stored(store).runId();
        runs.terminal(new RunResult.RunFailed(ended, "CANCELLED", "TEST", false, null, List.of()));
        String ofAnotherArm = stored(store).runId();
        execute("UPDATE runworker.work_run SET held_by='KUBERNETES' WHERE run_id=?", ofAnotherArm);

        List<String> owed = ofThisTest(disks.owed());

        assertEquals(List.of(inStore), owed);
        assertFalse(owed.contains(onDisk));
        assertFalse(disks.drop(inStore, () -> false), "the arm did not remove it");
        assertEquals(List.of(), ofThisTest(disks.owed()), "a try may read a whole object, so the next one waits a minute");
        aMinutePasses(inStore);
        assertEquals(List.of(inStore), ofThisTest(disks.owed()));
        assertTrue(disks.drop(inStore, () -> true));
        aMinutePasses(inStore);
        assertEquals(List.of(), ofThisTest(disks.owed()));
    }

    private void aMinutePasses(String build) throws SQLException {
        execute("UPDATE runworker.work_run SET release_checked_at=now()-interval '61 seconds' WHERE run_id=?", build);
    }

    /** A pass may end before the last disk, so the order of the list decides which one waits again. */
    @Test
    void theDiskThatWaitedLongestIsTheFirstOfThePass() throws SQLException {
        UUID store = knownStore();
        for (int build = 0; build < 6; build++) {
            stored(store);
        }
        for (int build = 0; build < 6; build++) {
            execute("UPDATE runworker.work_run SET release_checked_at=timestamp '1970-01-01' - interval '" + build
                    + " days' WHERE run_id=?", ids.get(build));
        }
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("ANALYZE runworker.work_run")) {
            ps.execute(); // Then the plan is the one of a table that has been in use.
        }

        assertEquals(ids.reversed(), ofThisTest(disks.owed()));
    }

    /** Its object is the only copy from here, so it lives exactly as long as the build. */
    @Test
    void theObjectOfABuildWithoutADiskIsDeletedAfterTheRelease() throws SQLException {
        String build = stored(knownStore()).runId();
        assertTrue(disks.drop(build, () -> true));
        runs.terminal(new RunResult.RunFailed(build, "CANCELLED", "TEST", false, null, List.of()));
        assertEquals(List.of(), owedDeletes());

        runs.released(build);

        assertEquals(List.of(build), owedDeletes());
    }

    /** The one copy of a build: neither the sweep's list nor the time of the call may be what protects it. */
    @Test
    void theDiskOfABuildThatNoStoreConfirmedIsNeverRemoved() {
        String onDisk = ready(knownStore()).runId();
        AtomicInteger removals = new AtomicInteger();

        assertFalse(disks.drop(onDisk, () -> removals.incrementAndGet() > 0));

        assertEquals(0, removals.get());
    }

    /** Both ways in which a build is marked released; every place in the worker uses one of them. */
    @Test
    void eachReleaseLeavesTheObjectOwedUntilItIsDeleted() {
        UUID store = knownStore();
        String removed = finished(store).runId();
        String gone = finished(store).runId();
        String waits = ready(store).runId();
        assertEquals(List.of(), owedDeletes(), "a build that was not released keeps its object");

        runs.released(removed);
        assertTrue(runs.releasedWhenGone(gone));

        List<String> owed = owedDeletes();
        assertTrue(owed.containsAll(List.of(removed, gone)));
        assertFalse(owed.contains(waits));
        objects.deleted(removed);
        assertEquals(List.of(gone), owedDeletes(), "one that was not deleted is tried again");
    }

    @Test
    void aBuildThatWasNeverMeantForAStoreOwesNoObject() {
        String onDisk = finished(null).runId();

        runs.released(onDisk);

        assertEquals(List.of(), owedDeletes());
    }

    /** Twenty objects that can never be deleted fill one pass. The next pass must reach the build after them. */
    @Test
    void objectsThatFailDoNotHoldUpALaterRelease() {
        UUID store = knownStore();
        for (int failing = 0; failing < HeldObjects.BATCH; failing++) {
            runs.released(finished(store).runId());
        }
        assertEquals(HeldObjects.BATCH, owedDeletes().size());

        String later = finished(store).runId();
        runs.released(later);

        assertTrue(owedDeletes().contains(later));
    }

    /** Its keys are gone here, so nobody could delete it: the row waits and takes no place in a pass. */
    @Test
    void anObjectOfAForgottenStoreIsNotTried() {
        UUID store = knownStore();
        String build = finished(store).runId();
        runs.released(build);
        stores.apply(new BuildStoresCurrent(List.of(), List.of(store)));

        assertEquals(List.of(), owedDeletes());
    }
}
