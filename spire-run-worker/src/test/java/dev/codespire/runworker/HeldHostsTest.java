package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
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
        // A host of another arm says nothing about who made the rows of this one.
        String named = buildOn("kubernetes:TEST-runs");
        execute("UPDATE runworker.work_run SET held_by='KUBERNETES' WHERE run_id=?", named);
        String changed = text("updated_at", old);

        assertEquals(1, here.hosts.nameOldRows());

        assertEquals(HERE, text("held_on", old));
        assertNull(text("held_on", ofAnotherArm));
        assertEquals("kubernetes:TEST-runs", text("held_on", named));
        assertEquals(changed, text("updated_at", old));
    }

    /** Else a second host could end the publication, and the publisher is here. A build that only waits has no publisher. */
    @Test
    void namesTheHostOfAnOpenPublicationToo() throws SQLException {
        String waiting = buildOn(null);
        String publishing = buildOn(null);
        String afterARollback = buildOn(HERE);
        for (String run : List.of(publishing, afterARollback)) {
            execute("""
                    UPDATE runworker.work_run SET state='publishing',published_on=NULL,permit='TEST'::bytea,
                        permit_id=gen_random_uuid() WHERE run_id=?
                    """, run);
        }

        assertEquals(3, here.hosts.nameOldRows());

        assertEquals(HERE, text("published_on", publishing));
        assertEquals(HERE, text("published_on", afterARollback));
        assertNull(text("published_on", waiting));
    }

    /** The store got the build after its row was read. Another host may publish it by now, so the unit may be a publisher only. */
    @Test
    void doesNotNameABuildThatAStoreGotMeanwhile() throws SQLException {
        buildOn(ELSEWHERE);
        String old = buildOn(null);
        units.add(old);
        arm.duringTheList = () -> isStoredNow(old);
        assertEquals(0, here.hosts.nameOldRows());

        assertNull(text("held_on", old));
    }

    private void isStoredNow(String build) {
        try {
            execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',"
                    + "data_key='TEST-key'::bytea,stored_at=now(),stored_bytes=1 WHERE run_id=?", build);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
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

    /** The start goes on: until a sweep gets an answer, nobody removes these builds. */
    @Test
    void aRuntimeThatIsAwayDoesNotStopTheStart() throws SQLException {
        buildOn(ELSEWHERE);
        String old = buildOn(null);
        arm.listFails = true;

        here.hosts.start(null);

        assertNull(text("held_on", old));
    }

    @Test
    void theStartNamesTheOldRows() throws SQLException {
        String old = buildOn(null);

        here.hosts.start(null);

        assertEquals(HERE, text("held_on", old));
    }

    @Test
    void theStartWarnsAboutAnotherName() throws SQLException {
        buildOn(ELSEWHERE);

        String said = LoggedText.of(HeldHosts.class, () -> here.hosts.start(null));

        assertTrue(said.contains("WHERE held_on='" + ELSEWHERE + "';"), said);
        assertTrue(said.contains("Never run one with the name of another host"), said);
    }

    /** Before it the host has no name yet, and the start would only log that. */
    @Test
    void theStartComesAfterTheHostHasItsNameAndBeforeTheChannels() throws NoSuchMethodException {
        int named = priorityOf(RunHost.class, "check");
        int started = priorityOf(HeldHosts.class, "start");

        assertTrue(named < started && started < Interceptor.Priority.LIBRARY_BEFORE, named + " and " + started);
    }

    private static int priorityOf(Class<?> bean, String observer) throws NoSuchMethodException {
        return bean.getDeclaredMethod(observer, StartupEvent.class).getParameters()[0].getAnnotation(Priority.class).value();
    }

    private String warning(HostWorker worker) {
        return LoggedText.of(HeldHosts.class, worker.hosts::warnAboutAnotherName);
    }

    /** A host that got a new name finds none of its builds, and nothing else would say why their disks stay. */
    @Test
    void warnsWhenEveryOpenRowNamesAnotherHost() throws SQLException {
        String open = buildOn(ELSEWHERE);

        String said = warning(here);
        for (String named : List.of("work_run SET held_on", "work_run SET published_on", "work_run SET given_back_on", "work_verify SET ran_on")) {
            assertTrue(said.contains("UPDATE runworker." + named + "='" + HERE + "' WHERE " + named.split(" ")[2]
                    + "='" + ELSEWHERE + "';"), said);
        }
        assertEquals("", warning(worker("off")), "it takes no builds, so it has none of its own");

        execute("UPDATE runworker.work_run SET released_at=now() WHERE run_id=?", open);
        assertEquals("", warning(here), "nothing is left there");
    }

    /** A build that ended before it had a unit is never released, so it would give this warning at each start. */
    @Test
    void aBuildThatNeverHadAUnitGivesNoWarning() throws SQLException {
        String ended = buildOn(ELSEWHERE);
        runs.terminal(new RunResult.RunFailed(ended, "CANCELLED", "TEST", false, null, List.of()));
        execute("UPDATE runworker.work_run SET unit_spec=NULL WHERE run_id=?", ended);

        assertEquals("", warning(here));
    }

    /** It may be a build of this host. */
    @Test
    void anOpenBuildWithoutAHostGivesNoWarning() throws SQLException {
        buildOn(ELSEWHERE);
        buildOn(null);

        assertEquals("", warning(here));
    }

    @Test
    void oneOpenBuildOfThisHostIsEnoughToSayNothing() throws SQLException {
        buildOn(ELSEWHERE);
        buildOn(HERE);

        assertFalse(warning(here).contains("UPDATE"));
    }
}
