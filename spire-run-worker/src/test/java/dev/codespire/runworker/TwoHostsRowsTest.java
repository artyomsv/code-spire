package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Two hosts of one arm on one database (artyomsv/code-spire#680). The build is on host A. Host B lists no unit and finds no
 * hold, which is what every host says of a build that is somewhere else.
 */
@QuarkusTest
class TwoHostsRowsTest extends HeldBuildCase {

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    private HostWorker a;
    private HostWorker b;

    @BeforeEach
    void wireTheHosts() {
        fixture.runtime.isUnitKept = false;
        a = hostOn(fixture.runtime, TestHosts.APPLICATION);
        HeldBuildArm empty = new HeldBuildArm(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
        empty.isUnitKept = false;
        empty.isHeld = false;
        b = hostOn(empty, "TEST-host-b");
    }

    private HostWorker hostOn(HeldBuildArm arm, String id) {
        return new HostWorker(HostWorker.tables(dataSource, mapper, encryption), arm, TestHosts.of(arm, id));
    }

    /** A build of host A that ended, and that is past the retention. */
    private String endedLongAgo() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        runs.terminal(superseded(build));
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '60 days' WHERE run_id=?", build.runId());
        return build.runId();
    }

    private void isInAStore(String runId) throws SQLException {
        execute("""
                UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST-key'::bytea,
                    stored_at=now(),stored_bytes=1,ready_sent_at=now() WHERE run_id=?
                """, runId);
    }

    private void isDropped(String runId) throws SQLException {
        isInAStore(runId);
        execute("UPDATE runworker.work_run SET handoff_dropped_at=now() WHERE run_id=?", runId);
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

    @Test
    void aClaimNamesTheHostOfTheWorker() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.command();

        assertTrue(b.stores.runs.claim(build).isClaimed());

        assertEquals("docker:TEST-host-b", text("held_on", build.runId()));
        assertEquals("DOCKER", text("held_by", build.runId()));
    }

    @Test
    void aSweepOfAnotherHostKeepsTheBuildAndItsHostCanReleaseIt() throws SQLException {
        String build = endedLongAgo();

        b.retention.sweep();
        assertNull(text("released_at", build));

        a.retention.sweep();
        assertNotNull(text("released_at", build));
        assertEquals(List.of("destroyed with 0 checks"), fixture.events);
    }

    /** Three questions, and each one alone must keep the build: a host may have got its name between two of them. */
    @Test
    void anotherHostIsNeverGivenAFinishedBuild() throws SQLException {
        String build = endedLongAgo();

        assertFalse(b.isDue(build));
        assertFalse(b.releases.stillDue(build));
        assertFalse(b.stores.runs.released(build));

        assertTrue(a.isDue(build));
        assertTrue(a.releases.stillDue(build));
        assertTrue(a.stores.runs.released(build));
    }

    @Test
    void anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved() throws SQLException {
        RunCommand.ExecuteWorkRun retired = fixture.waiting();
        assertTrue(runs.retire(retired.runId(), superseded(retired)));
        RunCommand.ExecuteWorkRun published = fixture.waiting();
        runs.terminal(new RunResult.RunFinished(published.runId(), "refs/heads/spire/TEST-build", List.of(), List.of(),
                null, false, List.of()));
        assertTrue(leases.take(retired.runId()));
        assertTrue(leases.take(published.runId()));

        b.removals.retired(retired.runId(), retired.work().publicationKey());
        b.removals.published(rowOf(published));

        for (String build : List.of(retired.runId(), published.runId())) {
            assertFalse(b.isOwedARemoval(build), "it is owed on the host that has it");
            assertTrue(a.isOwedARemoval(build));
            assertTrue(leases.find(build).isPresent(), "its lease stays too");
        }
        a.removals.owed();
        assertNotNull(text("released_at", retired.runId()));
        assertNotNull(text("released_at", published.runId()));
    }

    @Test
    void anotherHostNeverRecordsADroppedDisk() throws SQLException {
        String build = fixture.waiting().runId();
        isInAStore(build);

        assertFalse(b.disks.owed().contains(build));
        assertFalse(b.disks.drop(build, () -> fail("its disk is not here, so nothing says that it is gone")));
        assertNull(text("handoff_dropped_at", build));

        assertTrue(a.disks.owed().contains(build));
        assertTrue(a.disks.drop(build, () -> true));
    }

    /** Nothing of it is on host A any more, and host A may never come back. */
    @Test
    void anyDockerHostClosesABuildWhoseDiskIsDropped() throws SQLException {
        String build = endedLongAgo();
        isDropped(build);

        b.retention.sweep();

        assertNotNull(text("released_at", build));
    }

    /** In a namespace the anchor of the build stays after its disk, so only that namespace can remove the rest. */
    @Test
    void anotherNamespaceNeverClosesABuildWhoseAnchorStays() throws SQLException {
        String build = endedLongAgo();
        isDropped(build);
        b.arm.isUnitKept = true;

        b.retention.sweep();

        assertNull(text("released_at", build));
    }

    /** One stale time is a minute here, so another host waits for 12 minutes. */
    private boolean isAbandonedBy(HostWorker worker, String runId, Runnable stop) {
        RunResult.RunFailed failure = new RunResult.RunFailed(runId, "SALVAGE_FAILED", "TEST", false, null, List.of());
        return worker.stores.runs.abandonBuild(failure, Instant.now().minusSeconds(60), stop);
    }

    private String silentFor(int minutes) throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.command();
        assertTrue(runs.claim(build).isClaimed());
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '" + minutes + " minutes' WHERE run_id=?", build.runId());
        return build.runId();
    }

    private boolean isUnfinishedFor(HostWorker worker, String runId) {
        return worker.stores.runs.unfinished(Instant.now().minusSeconds(60)).stream()
                .anyMatch(held -> held.execution().runId().equals(runId));
    }

    /** With the times of a deployment: 10 minutes for its own host, and 2 hours for any other. */
    @Test
    void aBuildOfAnotherHostIsAbandonedAfterTwoHoursAndNotAtOnce() throws SQLException {
        String build = silentFor(11);
        assertFalse(isUnfinishedFor(b, build));
        assertFalse(isAbandonedBy(b, build, () -> fail("only a worker of its host can stop its agent")));

        String silent = silentFor(13);
        List<String> stops = new ArrayList<>();
        assertTrue(isUnfinishedFor(b, silent));
        assertTrue(isAbandonedBy(b, silent, () -> stops.add("TEST stopped")));
        assertEquals(List.of("TEST stopped"), stops);
    }

    @Test
    void twoWorkersOfOneHostStillReplaceEachOther() throws SQLException {
        HostWorker second = hostOn(fixture.runtime, TestHosts.APPLICATION);

        assertTrue(second.isDue(endedLongAgo()));
        String build = silentFor(2);
        assertTrue(isUnfinishedFor(second, build));
        assertTrue(isAbandonedBy(second, build, () -> { }), "a worker of its host does not wait");
    }

    /** The same arm is no proof: another host of it may have the build. A sweep names the row first. */
    @Test
    void nobodyRecordsABuildWithoutAHostAsGone() throws SQLException {
        String ended = endedLongAgo();
        String onADisk = fixture.waiting().runId();
        isInAStore(onADisk);
        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", ended);
        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", onADisk);

        for (HostWorker host : List.of(a, b)) {
            assertFalse(host.isDue(ended));
            assertFalse(host.releases.stillDue(ended));
            assertFalse(host.stores.runs.released(ended));
            assertFalse(host.disks.owed().contains(onADisk));
            assertFalse(host.disks.drop(onADisk, () -> fail("nobody knows whose disk it is")));
        }
        execute("UPDATE runworker.work_run SET release_pending=true WHERE run_id=?", ended);
        assertFalse(a.isOwedARemoval(ended));
        isDropped(ended);
        assertTrue(b.isOwedARemoval(ended), "nothing of it is on any host");
        assertTrue(b.stores.runs.released(ended));
    }

    /** Its worker died in an update. The item must not wait for ever, and a sweep names the row long before. */
    @Test
    void aBuildWithoutAHostIsAbandonedAfterTwoHoursAndNotAtOnce() throws SQLException {
        String build = silentFor(11);
        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", build);
        assertFalse(isUnfinishedFor(a, build));
        assertFalse(isAbandonedBy(a, build, () -> fail("another host may still build it")));

        String silent = silentFor(13);
        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", silent);
        assertTrue(isUnfinishedFor(a, silent));
        assertTrue(isAbandonedBy(a, silent, () -> { }));
    }

    /** The class alone hides which step failed, and the message can quote what a container has. */
    @Test
    void aRemovalThatFailsIsLoggedWithItsStackAndWithoutItsText() {
        RunCommand.ExecuteWorkRun retired = fixture.waiting();
        assertTrue(runs.retire(retired.runId(), superseded(retired)));
        fixture.runtime.duringDestroy = () -> {
            throw new IllegalStateException("TEST-secret-of-a-container");
        };

        String said = LoggedText.of(WorkRunWorker.class, a.removals::owed);

        assertTrue(said.contains(retired.runId()) && said.contains("HeldBuildArm.destroyHeld"), said);
        assertFalse(said.contains("TEST-secret-of-a-container"), said);
    }
}
