package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.encryption.EncryptionService;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;

/**
 * Two hosts of one arm on one database (artyomsv/code-spire#680). The builds are on host A, where {@code fixture} works too.
 * Host B lists no unit and finds no hold, which is what every host says of a build that is somewhere else.
 */
abstract class TwoHostsCase extends HeldBuildCase {

    static final String HOST_A = "docker:" + TestHosts.APPLICATION;

    /** Every host of the arm. */
    static final String ARM = "docker";
    static final String HOST_B = "docker:TEST-host-b";

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    HostWorker a;
    HostWorker b;

    @BeforeEach
    void wireTheHosts() {
        fixture.runtime.isUnitKept = false;
        a = hostOn(fixture.runtime, TestHosts.APPLICATION);
        b = hostOn(emptyArm(), "TEST-host-b");
    }

    static HeldBuildArm emptyArm() {
        HeldBuildArm empty = new HeldBuildArm(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
        empty.isUnitKept = false;
        empty.isHeld = false;
        empty.isCheckpointHere = false;
        return empty;
    }

    /** A worker of this host. It can read every build that a store has. */
    HostWorker hostOn(HeldBuildArm arm, String id) {
        return hostOn(arm, TestHosts.of(arm, id));
    }

    HostWorker hostOn(HeldBuildArm arm, RunHost named) {
        HostWorker host = new HostWorker(HostWorker.tables(dataSource, mapper, encryption), arm, named);
        storeOf(host).isConfirmed = true;
        storeOf(host).answer = StoreAnswer.THERE;
        return host;
    }

    static FakeStoredBuilds storeOf(HostWorker host) {
        return (FakeStoredBuilds) host.worker.builds.stored;
    }

    void isInAStore(String runId) throws SQLException {
        execute("""
                UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST-key'::bytea,
                    stored_at=now(),stored_bytes=1,ready_sent_at=now() WHERE run_id=?
                """, runId);
    }

    void isDropped(String runId) throws SQLException {
        isInAStore(runId);
        execute("UPDATE runworker.work_run SET handoff_dropped_at=now() WHERE run_id=?", runId);
    }

    /** A build of host A that a build store has too. */
    RunCommand.ExecuteWorkRun stored() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        isInAStore(build.runId());
        return build;
    }

    /** Host B checked the build, and its own removal failed. */
    RunCommand.VerifyWork leftOnB(RunCommand.ExecuteWorkRun build) {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        b.arm.passes.add(check.attemptId());
        b.arm.removalFails = true;
        b.worker.check(check);
        assertTrue(b.worker.checked.containsKey(check.attemptId()), "host B can check it");
        return check;
    }

    String text(String column, String runId) throws SQLException {
        List<String> rows = texts("SELECT " + column + "::text FROM runworker.work_run WHERE run_id=?", runId);
        assertTrue(!rows.isEmpty(), "no row of " + runId);
        return rows.getFirst();
    }

    /** The hosts that may have something of this build beside the build itself. */
    List<String> hostsOfGuests(String runId) throws SQLException {
        return texts("SELECT host FROM runworker.work_guest WHERE run_id=? ORDER BY host", runId);
    }

    List<String> texts(String sql, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            List<String> texts = new ArrayList<>();
            try (ResultSet row = ps.executeQuery()) {
                while (row.next()) {
                    texts.add(row.getString(1));
                }
            }
            return texts;
        }
    }

    /** The build ended, and is past the retention. */
    void endedLongAgo(String runId) throws SQLException {
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '60 days' WHERE run_id=?", runId);
    }

    static long removalsOn(HostWorker host) {
        return host.arm.events.stream().filter(event -> event.startsWith("destroyed")).count();
    }
}
