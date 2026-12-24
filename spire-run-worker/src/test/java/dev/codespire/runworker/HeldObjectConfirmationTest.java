package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What is written when the store confirms an object, and what a worker that died before that leaves. */
@QuarkusTest
class HeldObjectConfirmationTest extends HeldObjectCase {

    @Test
    void aConfirmedObjectIsRecordedOnceWithItsSize() throws SQLException {
        UUID store = knownStore();
        String build = ready(store).runId();
        assertEquals(OptionalLong.empty(), objects.storedBytes(build));

        assertTrue(objects.stored(build, 4096));
        assertEquals(OptionalLong.of(4096), objects.storedBytes(build));

        assertEquals(store, objects.confirmed(build).orElseThrow().storeId());
        assertEquals(4096, storedBytes(build));
        assertFalse(objects.stored(build, 1), "it was confirmed before");
        assertEquals(4096, storedBytes(build));
    }

    @Test
    void theAgeOfAConfirmationIsCountedByTheDatabase() throws SQLException {
        String build = ready(knownStore()).runId();
        assertFalse(objects.wasStoredBefore(build, Duration.ZERO), "it was never confirmed");
        assertTrue(objects.stored(build, 4096));

        execute("UPDATE runworker.work_run SET stored_at=now()-interval '44 minutes' WHERE run_id=?", build);
        assertFalse(objects.wasStoredBefore(build, Duration.ofMinutes(45)));
        execute("UPDATE runworker.work_run SET stored_at=now()-interval '46 minutes' WHERE run_id=?", build);
        assertTrue(objects.wasStoredBefore(build, Duration.ofMinutes(45)));
    }

    @Test
    void aBuildWithoutAnObjectOrOneThatWasReleasedIsNotRecorded() {
        String onDisk = ready(null).runId();
        String released = finished(knownStore()).runId();
        runs.released(released);

        assertFalse(objects.stored(onDisk, 1));
        assertFalse(objects.stored(released, 1));

        assertTrue(objects.confirmed(released).isEmpty());
        assertEquals(List.of(released), owedDeletes(), "its object is deleted, confirmed or not");
    }

    private long storedBytes(String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT stored_bytes FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                return row.getLong(1);
            }
        }
    }

    /** Its row still names the object, so the release that follows a dead worker's build deletes that too. */
    @Test
    void aBuildWhoseWorkerDiedAfterTheUploadOwesItsObject() {
        for (boolean isConfirmed : List.of(false, true)) {
            RunCommand.ExecuteWorkRun build = command(knownStore());
            runs.claim(build);
            runs.saveUnit(build.runId(), HeldBuildFixture.unit(build.runId()));
            assertEquals(isConfirmed, isConfirmed && objects.stored(build.runId(), 1));

            runs.abandonBuild(new RunResult.RunFailed(build.runId(), "SALVAGE_FAILED", "TEST", false, null, List.of()),
                    java.time.Instant.now(), () -> { });

            assertFalse(ofThisTest(disks.owed()).contains(build.runId()), "it never became ready, so its disk stays");
            runs.released(build.runId());
            assertTrue(owedDeletes().contains(build.runId()), "confirmed: " + isConfirmed);
        }
    }
}
