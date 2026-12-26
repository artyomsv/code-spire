package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** What is left of a finished build when its store, its object or its worker fails, on a real daemon and a real store. */
@QuarkusTest
class StoredBuildFaultIT extends StoredBuildCase {
    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    /** Nothing was claimed and nothing was made, so the next permit finds the build as it was. */
    @Test
    void aSilentStoreKeepsTheBuildForTheNextPermit() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-silent");
        server.pause();
        try {
            publish(command);
        } finally {
            server.resume();
        }
        assertEquals("ready", store.find(command.runId()).orElseThrow().state());
        assertEquals("", resources(command));
        assertFalse(origin.hasBranch(command.execution().branch()));

        publish(command);

        assertEquals(readyOf(command).head(), origin.commitOf(command.execution().branch()));
    }

    /** As after a worker that died before it wrote down what its publisher did, and a clean-up of ended containers. */
    @Test
    void aPublisherThatIsGoneWithWhatItDidIsNotMadeAgain() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-pruned");
        publish(command);
        assertInstanceOf(RunResult.RunFinished.class, store.find(command.runId()).orElseThrow().terminal());

        update("UPDATE runworker.work_run SET state='publishing',final_result=NULL,final_sent_at=NULL,release_pending=false,"
                + "released_at=NULL WHERE run_id=?", command.runId());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (store.find(command.runId()).orElseThrow().terminal() == null) {
            assertTrue(System.nanoTime() < deadline, "no recovery ended the publication");
            worker.recover();
        }

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                store.find(command.runId()).orElseThrow().terminal());
        assertTrue(failed.detail().contains("PUBLICATION_UNKNOWN"), failed.detail());
        assertEquals("", resources(command), "no second publisher");
    }

    /** A store that refuses the upload costs nothing: the build is used as if Disk were selected. */
    @Test
    void aBuildThatCouldNotBeSentIsUsedFromItsDisk() throws Exception {
        RunCommand.ExecuteWorkRun command = command("stored-refused");
        execute(command.withStore(storeFor(command.runId(), "TEST-SECRET-NOT-REAL-WRONG")));

        assertEquals(HeldIn.disk("access_denied").at(TwoHostsCase.HOST_A), readyOf(command).heldIn());
        assertChecked(command, null);
        control.onControl(verifiedTestPermit(command, readyOf(command)));

        assertInstanceOf(RunResult.RunFinished.class, store.find(command.runId()).orElseThrow().terminal());
        assertEquals(readyOf(command).head(), origin.commitOf(command.execution().branch()));
    }

    /** As after a worker that died when the unit was gone and the row did not say so. */
    @Test
    void aRemovalThatWasNotWrittenDownIsWrittenByALaterPass() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-unwritten");
        update("UPDATE runworker.work_run SET handoff_dropped_at=NULL WHERE run_id=?", command.runId());

        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!isRemovalWritten(command)) {
            assertTrue(System.nanoTime() < deadline, "no pass wrote the removal down");
            update("UPDATE runworker.work_run SET release_checked_at=NULL WHERE run_id=?", command.runId());
            worker.recover();
        }
        publish(command);

        assertEquals(readyOf(command).head(), origin.commitOf(command.execution().branch()));
    }

    private boolean isRemovalWritten(RunCommand.ExecuteWorkRun command) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT handoff_dropped_at IS NOT NULL FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, command.runId());
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                return row.getBoolean(1);
            }
        }
    }

    @Test
    void anObjectThatWasDeletedIsALostBuild() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-deleted");
        calls.delete(storeId, objects.find(command.runId()).orElseThrow().name());

        publish(command);

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                store.find(command.runId()).orElseThrow().terminal());
        assertTrue(failed.detail().contains("CHECKPOINT_MISSING"), failed.detail());
        assertFalse(origin.hasBranch(command.execution().branch()));
    }
}
