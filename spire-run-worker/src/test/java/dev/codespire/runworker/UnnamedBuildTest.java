package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The removal of a build of an older worker, before a sweep gave its row a host. */
@QuarkusTest
class UnnamedBuildTest extends HeldBuildCase {

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    private HostWorker here;

    @BeforeEach
    void wireTheHost() {
        fixture.runtime.isUnitKept = false;
        here = new HostWorker(HostWorker.tables(dataSource, mapper, encryption), fixture.runtime,
                TestHosts.of(fixture.runtime, TestHosts.APPLICATION));
    }

    /** A build that was replaced. */
    private RunCommand.ExecuteWorkRun retired() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        assertTrue(runs.retire(build.runId(), superseded(build)));
        namesNoHost(build);
        return build;
    }

    private void namesNoHost(RunCommand.ExecuteWorkRun build) throws SQLException {
        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", build.runId());
    }

    private void remove(RunCommand.ExecuteWorkRun build) {
        here.removals.retired(build.runId(), build.work().publicationKey());
    }

    private String text(String column, RunCommand.ExecuteWorkRun build) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT " + column + "::text FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, build.runId());
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                return row.getString(1);
            }
        }
    }

    @Test
    void aRetiredBuildGetsItsHostAndIsRecorded() throws SQLException {
        RunCommand.ExecuteWorkRun build = retired();

        remove(build);

        assertEquals("docker:" + TestHosts.APPLICATION, text("held_on", build));
        assertNotNull(text("released_at", build));
    }

    @Test
    void aPublishedBuildGetsItsHostAndIsRecorded() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        runs.terminal(new RunResult.RunFinished(build.runId(), "refs/heads/spire/TEST-build", List.of(), List.of(),
                null, false, List.of()));
        namesNoHost(build);

        here.removals.published(rowOf(build));

        assertEquals("docker:" + TestHosts.APPLICATION, text("held_on", build));
        assertNotNull(text("released_at", build));
    }

    /** Its containers are gone after the first try, so only the row can say whose it is. */
    @Test
    void aRemovalThatFailsHalfwayIsStillOwedHere() throws SQLException {
        RunCommand.ExecuteWorkRun build = retired();
        fixture.runtime.duringDestroy = () -> {
            throw new IllegalStateException("TEST daemon refused");
        };
        assertThrows(IllegalStateException.class, () -> remove(build));
        assertNull(text("released_at", build));

        fixture.runtime.duringDestroy = () -> { };
        fixture.runtime.isListed = false;
        fixture.runtime.isHeld = false;
        here.removals.owed();

        assertNotNull(text("released_at", build));
    }

    /** It has the hold too, and the disk may be on another host. */
    @Test
    void aPublisherAloneNamesNoStoredBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = retired();
        execute("""
                UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST-key'::bytea,
                    stored_at=now(),stored_bytes=1,ready_sent_at=now() WHERE run_id=?
                """, build.runId());
        fixture.runtime.isCheckpointHere = false;

        remove(build);
        assertNull(text("held_on", build));
        assertNull(text("released_at", build));

        fixture.runtime.isCheckpointHere = true;
        remove(build);
        assertNotNull(text("released_at", build));
    }
}
