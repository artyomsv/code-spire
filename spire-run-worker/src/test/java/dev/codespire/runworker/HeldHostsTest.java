package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which host an old row is given to. The question is about the whole table, so it holds the rows of one case only. */
@QuarkusTest
class HeldHostsTest extends HeldBuildCase {
    private static final String HERE = "docker:TEST-host-a";
    private static final String ELSEWHERE = "docker:TEST-host-b";

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    /** The runs whose unit the runtime of this host lists. */
    private final List<String> units = new CopyOnWriteArrayList<>();
    private final HeldBuildArm arm = new HeldBuildArm(units, new CopyOnWriteArrayList<>());
    private HostWorker here;

    @BeforeEach
    void onlyTheRowsOfThisCase() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("DELETE FROM runworker.work_run")) {
            ps.executeUpdate();
        }
        arm.isUnitKept = false;
        here = worker("on");
    }

    private HostWorker worker(String lane) {
        return new HostWorker(HostWorker.tables(dataSource, mapper, encryption), arm,
                TestHosts.of(arm, "TEST-host-a", lane));
    }

    /** A build that waits, on this host or as an older worker wrote it. */
    private String buildOn(String host) throws SQLException {
        String build = fixture.waiting().runId();
        execute("UPDATE runworker.work_run SET updated_at=timestamp '1970-01-01',held_on="
                + (host == null ? "NULL" : "'" + host + "'") + " WHERE run_id=?", build);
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

    /** The time of the row starts the retention, so a name must not change it. */
    @Test
    void namesTheOldRowsOfItsArm() throws SQLException {
        String old = buildOn(null);
        String ofAnotherArm = buildOn(null);
        execute("UPDATE runworker.work_run SET held_by='KUBERNETES' WHERE run_id=?", ofAnotherArm);
        String changed = text("updated_at", old);

        assertEquals(1, here.hosts.nameOldRows());

        assertEquals(HERE, text("held_on", old));
        assertNull(text("held_on", ofAnotherArm));
        assertEquals(changed, text("updated_at", old));
    }

    /** Which of the two made the old rows is not known, and a wrong name would let it record them as gone. */
    @Test
    void aSecondHostNamesNothing() throws SQLException {
        buildOn(ELSEWHERE);
        String old = buildOn(null);

        assertEquals(0, here.hosts.nameOldRows());

        assertNull(text("held_on", old));
    }

    @Test
    void aHostWithItsLaneOffNamesOnlyWhatItHas() throws SQLException {
        String itsOwn = buildOn(null);
        String other = buildOn(null);
        units.add(itsOwn);

        assertEquals(1, worker("off").hosts.nameOldRows());

        assertEquals(HERE, text("held_on", itsOwn));
        assertNull(text("held_on", other));
    }

    /** The host that made it may start later. */
    @Test
    void aHostWithItsLaneOffLeavesARowWithoutAHost() throws SQLException {
        String old = buildOn(null);

        assertEquals(0, worker("off").hosts.nameOldRows());

        assertNull(text("held_on", old));
    }

    /** By now another host is known, so only its unit says whose it is. The sweep asks each time. */
    @Test
    void aRowWrittenAfterARollbackIsNamedByTheHostThatHasItsUnit() throws SQLException {
        buildOn(ELSEWHERE);
        String afterTheRollback = buildOn(null);
        units.add(afterTheRollback);

        here.retention.sweep();

        assertEquals(HERE, text("held_on", afterTheRollback));
    }

    /** A publisher of a build in a store may be on any host, and a list shows it like the build itself. */
    @Test
    void aPublisherOfAStoredBuildDoesNotSayWhereTheBuildWasMade() throws SQLException {
        buildOn(ELSEWHERE);
        String stored = buildOn(null);
        execute("""
                UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST-key'::bytea,
                    stored_at=now(),stored_bytes=1 WHERE run_id=?
                """, stored);
        units.add(stored);
        arm.isCheckpointHere = false;

        assertEquals(0, here.hosts.nameOldRows());

        arm.isCheckpointHere = true;
        assertEquals(1, here.hosts.nameOldRows());
    }

    /** The start goes on: until a sweep gets an answer, the arm decides for these rows. */
    @Test
    void aRuntimeThatIsAwayDoesNotStopTheStart() throws SQLException {
        buildOn(ELSEWHERE);
        String old = buildOn(null);
        arm.listFails = true;

        here.hosts.start(null);

        assertNull(text("held_on", old));
    }

    private String warning(HostWorker worker) {
        return LoggedText.of(HeldHosts.class, worker.hosts::warnAboutAnotherName);
    }

    /** A host that got a new name finds none of its builds, and nothing else would say why their disks stay. */
    @Test
    void warnsWhenEveryOpenRowNamesAnotherHost() throws SQLException {
        String open = buildOn(ELSEWHERE);

        String said = warning(here);
        assertTrue(said.contains("UPDATE runworker.work_run SET held_on='" + HERE + "' WHERE held_on='" + ELSEWHERE + "';"), said);
        assertEquals("", warning(worker("off")), "it takes no builds, so it has none of its own");

        execute("UPDATE runworker.work_run SET released_at=now() WHERE run_id=?", open);
        assertEquals("", warning(here), "nothing is left there");
    }

    @Test
    void oneOpenBuildOfThisHostIsEnoughToSayNothing() throws SQLException {
        buildOn(ELSEWHERE);
        buildOn(HERE);

        assertFalse(warning(here).contains("UPDATE"));
    }
}
