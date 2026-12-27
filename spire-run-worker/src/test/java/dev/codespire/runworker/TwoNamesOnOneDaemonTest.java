package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A new name for a host, while a worker with the old one still runs. Both are on one daemon, and a removal there takes everything
 * of a run, whoever made it.
 */
@QuarkusTest
class TwoNamesOnOneDaemonTest extends TwoHostsCase {

    private static final String DAEMON = "TEST-daemon";

    /** Long enough for a free lock, and short for one that is never free. */
    private static final Duration SHORT = Duration.ofSeconds(5);

    private HostWorker old;
    private HostWorker renamed;

    /** What the worker with the other name could do while the daemon worked. */
    private final List<Boolean> others = new CopyOnWriteArrayList<>();

    @BeforeEach
    void twoNames() {
        old = hostOn(fixture.runtime, TestHosts.onDaemon(fixture.runtime, TestHosts.APPLICATION, DAEMON));
        renamed = hostOn(fixture.runtime, TestHosts.onDaemon(fixture.runtime, "TEST-host-a2", DAEMON));
    }

    private boolean isClaimedOn(HostWorker host, RunCommand.ExecuteWorkRun build) {
        return host.stores.publications.attempt(permitOf(build), WaitLimit.of(SHORT)).isClaimed();
    }

    @Test
    void aPublicationWaitsForTheRemovalOfAGuestUnderTheOtherName() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        execute("UPDATE runworker.work_run SET held_on='docker:TEST-host-b' WHERE run_id=?", build.runId());
        execute("INSERT INTO runworker.work_guest(host,run_id) VALUES ('" + HOST_A + "',?)", build.runId());
        fixture.runtime.isCheckpointHere = false;
        fixture.runtime.duringDestroy = () -> others.add(isClaimedOn(renamed, build));

        new GuestUnits(old.worker.builds, old.arm).remove();

        assertEquals(List.of(false), others);
        assertTrue(isClaimedOn(renamed, build), "the daemon is done");
    }

    @Test
    void aPublicationWaitsForTheDiskThatGoesUnderTheOtherName() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();

        assertTrue(old.disks.drop(build.runId(), () -> {
            others.add(isClaimedOn(renamed, build));
            return true;
        }));

        assertEquals(List.of(false), others);
        assertTrue(isClaimedOn(renamed, build), "it reads the store");
    }

    @Test
    void aPublicationWaitsForAStopUnderTheOtherName() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        HeldStops stops = new HeldStops();
        stops.dataSource = dataSource;
        stops.host = old.stores.runs.host;

        assertTrue(stops.whileUnused(build.runId(), Duration.ofDays(1), () -> others.add(isClaimedOn(renamed, build))));

        assertEquals(List.of(false), others);
        assertTrue(isClaimedOn(renamed, build));
    }

    /** Its daemon did not answer at the start. It has the same name, so that alone must keep them apart. */
    @Test
    void aWorkerThatDoesNotKnowItsDaemonWaitsForOneOfItsNameThatDoes() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();

        assertTrue(old.disks.drop(build.runId(), () -> {
            others.add(isClaimedOn(a, build));
            return true;
        }));

        assertEquals(List.of(false), others);
    }

    /** The database counts the wait for each lock from zero, so two locks could take twice the time. */
    @Test
    void theTimeOfAPermitCoversTheLocksOfTheNameAndOfTheDaemon() throws Exception {
        RunCommand.ExecuteWorkRun build = stored();
        try (Connection name = dataSource.getConnection(); Connection daemon = dataSource.getConnection()) {
            name.setAutoCommit(false);
            daemon.setAutoCommit(false);
            HeldBuildRows.lockAlone(name, a.stores.runs.host, build.runId());
            HeldBuildRows.lockAlone(daemon, renamed.stores.runs.host, build.runId());
            long start = System.nanoTime();
            Future<HeldClaim> publishing = threads.submit(
                    () -> old.stores.publications.attempt(permitOf(build), WaitLimit.of(Duration.ofSeconds(4))));
            until(() -> System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3));
            name.rollback();

            assertEquals(HeldClaim.REFUSED, publishing.get(30, TimeUnit.SECONDS));
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(6), "the second lock got a time of its own");
            daemon.rollback();
        }
    }

    /** Its daemon may never answer, and the other one works. */
    @Test
    void aPublicationOnAnotherDaemonWaitsForNothing() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        HostWorker elsewhere = hostOn(emptyArm(), TestHosts.onDaemon(emptyArm(), "TEST-host-b", "TEST-other-daemon"));

        old.disks.drop(build.runId(), () -> others.add(isClaimedOn(elsewhere, build)));

        assertEquals(List.of(true), others);
    }

    /** It has its row and no container yet, so the daemon does not know of it. */
    @Test
    void aDiskStaysForACheckThatWasJustClaimedUnderTheOtherName() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        assertTrue(renamed.stores.verifies.claim(HeldBuildFixture.checkOf(build)).isClaimed());

        assertFalse(old.disks.drop(build.runId(), () -> fail("the check reads it")));

        execute("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '2 days' WHERE run_id=?", build.runId());
        assertTrue(old.disks.drop(build.runId(), () -> true), "its worker is gone");
    }
}
