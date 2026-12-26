package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Whose the builds without a host are, once another host has started. It holds the rows of one case only. */
@QuarkusTest
class KnownHostsTest extends HeldBuildCase {
    private static final String HERE = "docker:TEST-host-a";
    private static final String ELSEWHERE = "docker:TEST-host-b";

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    /** Its runtime lists no unit. */
    private final HeldBuildArm arm = new HeldBuildArm(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
    private HostWorker here;

    @BeforeEach
    void onlyTheRowsOfThisCase() throws SQLException {
        deleteAll("work_run");
        noHostHasStarted();
        arm.isUnitKept = false;
        here = worker("on");
    }

    /** The hosts of this class would be known to the other ones. */
    @AfterEach
    void noHostHasStarted() throws SQLException {
        deleteAll("run_host");
    }

    private void deleteAll(String table) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("DELETE FROM runworker." + table)) {
            ps.executeUpdate();
        }
    }

    private HostWorker worker(String lane) {
        return new HostWorker(HostWorker.tables(dataSource, mapper, encryption), arm, TestHosts.of(arm, "TEST-host-a", lane));
    }

    private String buildOn(String host) throws SQLException {
        String build = fixture.waiting().runId();
        execute("UPDATE runworker.work_run SET held_on=" + (host == null ? "NULL" : "'" + host + "'") + " WHERE run_id=?", build);
        return build;
    }

    /** One of an older worker, past the retention. */
    private String endedLongAgo() throws SQLException {
        String build = buildOn(null);
        runs.terminal(new RunResult.RunFailed(build, "CANCELLED", "TEST", false, null, List.of()));
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '60 days' WHERE run_id=?", build);
        return build;
    }

    private String text(String column, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT " + column + "::text FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                return row.getString(1);
            }
        }
    }

    /** Host B started first with its build lane off, and its runtime did not list its units. */
    @Test
    void aHostThatHasOnlyStartedIsKnownAndGetsItsBuildsLater() throws SQLException {
        String old = endedLongAgo();
        HeldBuildArm armOfB = new HeldBuildArm(new CopyOnWriteArrayList<>(List.of(old)), new CopyOnWriteArrayList<>());
        armOfB.listFails = true;
        HostWorker b = new HostWorker(HostWorker.tables(dataSource, mapper, encryption), armOfB,
                TestHosts.of(armOfB, "TEST-host-b", "off"));
        b.hosts.start(null);
        assertNull(text("held_on", old));
        arm.isHeld = false;

        here.hosts.start(null);
        here.retention.sweep();

        assertNull(text("held_on", old));
        assertNull(text("released_at", old), "nobody has found it yet");

        armOfB.listFails = false;
        b.retention.sweep();
        assertEquals(ELSEWHERE, text("held_on", old));
        assertNotNull(text("released_at", old));
    }

    /** A cluster on the same database is not another host of this arm. */
    @Test
    void aHostOfAnotherArmThatHasStartedChangesNothing() throws SQLException {
        String old = buildOn(null);
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO runworker.run_host(host,arm) VALUES ('kubernetes:TEST-runs','KUBERNETES')")) {
            ps.executeUpdate();
        }

        here.hosts.start(null);
        here.hosts.start(null); // Known already, which is no fault.

        assertEquals(HERE, text("held_on", old));
    }

    /** With one host nobody has to do anything, also when nothing of a build is left. */
    @Test
    void oneHostReleasesAnOldBuildWhoseUnitIsGone() throws SQLException {
        String old = endedLongAgo();
        arm.isHeld = false;

        assertEquals("", LoggedText.of(KnownHosts.class, () -> here.hosts.start(null)));
        here.retention.sweep();

        assertNotNull(text("released_at", old));
    }

    @Test
    void theStartSaysThatOldBuildsNeedAHost() throws SQLException {
        buildOn(ELSEWHERE);
        String old = buildOn(null);

        String said = LoggedText.of(KnownHosts.class, () -> here.hosts.start(null));
        assertTrue(said.contains("name no host") && (said.contains("[1]") || said.contains("1 finished")), said);
        assertEquals("", LoggedText.of(KnownHosts.class, () -> worker("off").hosts.start(null)),
                "the host that names them may start later");

        execute("UPDATE runworker.work_run SET released_at=now() WHERE run_id=?", old);
        assertEquals("", LoggedText.of(KnownHosts.class, () -> here.hosts.start(null)));
    }

    /** Any Docker host closes it. In a namespace its anchor stays, so there it needs a host. */
    @Test
    void theStartSaysNothingAboutABuildWhoseDiskWasDropped() throws SQLException {
        buildOn(ELSEWHERE);
        execute("""
                UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST-key'::bytea,
                    stored_at=now(),stored_bytes=1,handoff_dropped_at=now() WHERE run_id=?
                """, buildOn(null));

        assertEquals("", LoggedText.of(KnownHosts.class, () -> here.hosts.start(null)));

        arm.isUnitKept = true;
        assertTrue(LoggedText.of(KnownHosts.class, () -> here.hosts.start(null)).contains("name no host"));
    }
}
