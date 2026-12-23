package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.WorkRunBinding;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The object of a build in the tables: named with the claim, and owed until it is deleted. */
@QuarkusTest
class HeldObjectsTest extends BuildStoreCase {

    @Inject
    HeldObjects objects;

    @Inject
    HeldDisks disks;

    @Inject
    WorkRunStore runs;

    private final List<String> ids = new ArrayList<>();

    @AfterEach
    void deleteRuns() throws SQLException {
        for (String id : ids) {
            for (String table : List.of("work_run", "run_claim", "run_lease")) {
                execute("DELETE FROM runworker." + table + " WHERE run_id=?", id);
            }
        }
    }

    private void execute(String sql, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            assertTrue(ps.executeUpdate() >= 0);
        }
    }

    private RunCommand.ExecuteWorkRun command(UUID store) {
        String id = "TEST-held-object-" + UUID.randomUUID();
        ids.add(id);
        RunCommand.ExecuteWorkRun plain = new RunCommand.ExecuteWorkRun(new RunCommand.ExecuteRun(id,
                HeldRunLauncherTest.COMMAND.execution().repo(), "https://example.invalid/TEST/repo.git", "main",
                "a".repeat(40), "spire/TEST-build", "TEST-prompt", "TEST-harness", "TEST-model", "TEST-agent-image",
                List.of(), 60, "TEST-scm-ciphertext", "TEST-harness-ciphertext"),
                new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)));
        return store == null ? plain : plain.withStore(new SealedBuildStore(store, 1, "TEST-ciphertext"));
    }

    private RunCommand.ExecuteWorkRun ready(UUID store) {
        RunCommand.ExecuteWorkRun build = command(store);
        runs.claim(build);
        runs.saveUnit(build.runId(), HeldBuildFixture.unit(build.runId()));
        runs.buildResult(HeldBuildFixture.ready(build));
        return build;
    }

    private RunCommand.ExecuteWorkRun stored(UUID store) throws SQLException {
        RunCommand.ExecuteWorkRun build = ready(store);
        execute("UPDATE runworker.work_run SET stored_at=now(),stored_bytes=1 WHERE run_id=?", build.runId());
        return build;
    }

    private RunCommand.ExecuteWorkRun finished(UUID store) {
        RunCommand.ExecuteWorkRun build = ready(store);
        runs.terminal(new RunResult.RunFailed(build.runId(), "CANCELLED", "TEST", false, null, List.of()));
        return build;
    }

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
        assertEquals(List.of(inStore), ofThisTest(disks.owed()));
        assertTrue(disks.drop(inStore, () -> true));
        assertEquals(List.of(), ofThisTest(disks.owed()));
    }

    private List<String> ofThisTest(List<String> found) {
        return found.stream().filter(ids::contains).toList();
    }

    private List<String> owedDeletes() {
        return ofThisTest(objects.owedDeletes().stream().map(HeldObjects.Owed::runId).toList());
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
