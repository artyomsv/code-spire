package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What the removal of a guest may cost the others, and when a host that is silent is not lost. */
@QuarkusTest
class TwoHostsGuestGuardsTest extends TwoHostsCase {

    private void removeGuestsOfB() {
        new GuestUnits(b.worker.builds, b.arm).remove();
    }

    /** The hosts of a case start by hand here. Another class would find them as known hosts. */
    @AfterEach
    void hostBNeverStarted() throws SQLException {
        execute("DELETE FROM runworker.run_host WHERE host=?", HOST_B);
    }

    /** A daemon that says nothing would keep the lock, and every user on its host waits for it. The other hosts never do. */
    @Test
    void theDaemonIsAskedOnceBeforeTheLock() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        List<String> asked = new ArrayList<>();
        b.arm.beforeTheHold = () -> asked.add("question: " + whoMayGoOn(build.runId()));
        b.arm.duringDestroy = () -> asked.add("removal: " + whoMayGoOn(build.runId()));

        removeGuestsOfB();

        assertEquals(List.of("question: host A true, host B true", "removal: host A true, host B false"), asked);
    }

    private String whoMayGoOn(String runId) {
        return "host A " + isFree(c -> HeldBuildRows.lockForUse(c, a.stores.runs.host, runId))
                + ", host B " + isFree(c -> HeldBuildRows.lockForUse(c, b.stores.runs.host, runId));
    }

    private boolean isFree(BuildTransaction.Lock lock) {
        try {
            return BuildTransaction.under(dataSource, lock, c -> true);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void aPassWhoseTimeIsOverRemovesNothing() throws SQLException {
        leftOnB(stored());
        b.worker.builds.stored.passLimit = Duration.ZERO;

        removeGuestsOfB();

        assertEquals(0, removalsOn(b));
    }

    @Test
    void aPassEndsAtTheFirstRefusal() throws SQLException {
        leftOnB(stored());
        leftOnB(stored());
        b.arm.duringDestroy = () -> {
            throw new IllegalStateException("TEST daemon refused");
        };

        removeGuestsOfB();

        assertEquals(1, removalsOn(b));
    }

    /** One of an older worker, which may be on this host. */
    @Test
    void aRunningCheckThatNamesNoHostKeepsTheGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        b.stores.verifies.claim(HeldBuildFixture.checkOf(build));
        execute("UPDATE runworker.work_verify SET ran_on=NULL,owner_seen_at=now()-interval '13 days' WHERE run_id=?",
                build.runId());

        removeGuestsOfB();

        assertEquals(0, removalsOn(b));
    }

    /** The push is recorded, and nothing of the build is owed any more. Its publisher still has the forge credential. */
    @Test
    void aPublisherThatIsLeftAfterThePushIsRemovedByTheNextWorkerOfItsHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        b.arm.duringDestroy = () -> {
            throw new IllegalStateException("TEST the worker died before its cleanup");
        };
        b.worker.builds.publish(permitOf(build));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        fixture.builds.recover();
        assertNotNull(text("released_at", build.runId()));
        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()));

        b.arm.duringDestroy = () -> { };
        b.arm.events.clear();
        hostOn(b.arm, "TEST-host-b").worker.builds.recover();

        assertEquals(1, removalsOn(b));
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    private RunCommand.ExecuteWorkRun silentPublicationOfB() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        assertTrue(b.stores.publications.claim(permitOf(build)));
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '3 hours' WHERE run_id=?", build.runId());
        execute("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '3 hours' WHERE run_id=?", build.runId());
        return build;
    }

    /** One stale time is a minute here, and it wrote its heartbeat for one second less. */
    private HeartbeatLiveness hostAJustCameBack() {
        HeartbeatLiveness back = HeartbeatLivenessTest.started();
        back.written();
        back.clock = HeartbeatLivenessTest.at(Duration.ofSeconds(59));
        fixture.builds.liveness = back;
        return back;
    }

    private boolean isListedOnA(RunCommand.ExecuteWorkRun build) {
        return a.stores.runs.unfinished(Instant.now().minusSeconds(60)).stream()
                .anyMatch(held -> held.execution().runId().equals(build.runId()));
    }

    /** It has just started again, and has not looked at its publications yet. It can read what its publisher did. */
    @Test
    void aHostThatIsBackKeepsItsSilentPublication() throws SQLException {
        RunCommand.ExecuteWorkRun build = silentPublicationOfB();
        assertTrue(isListedOnA(build), "the case this test is for");
        WorkRunStore.Held listed = rowOf(build);

        KnownHosts.add(dataSource, b.stores.runs.host);

        assertFalse(isListedOnA(build));
        new LostPublication(fixture.builds).end(listed, Instant.now().minusSeconds(60));
        assertEquals("publishing", rowOf(build).state(), "it came back after the list");

        execute("UPDATE runworker.run_host SET seen_at=now()-interval '2 minutes' WHERE host=?", HOST_B);
        fixture.builds.recover();
        assertInstanceOf(RunResult.RunFailed.class, rowOf(build).terminal());
    }

    @Test
    void aStartAndAHeartbeatAreSignsOfLifeOfTheirHost() throws SQLException {
        for (Runnable sign : List.<Runnable>of(() -> KnownHosts.add(dataSource, b.stores.runs.host), b.stores.leases::heartbeat)) {
            KnownHosts.add(dataSource, b.stores.runs.host);
            execute("UPDATE runworker.run_host SET seen_at=NULL WHERE host=?", HOST_B);

            sign.run();

            assertNotNull(texts("SELECT seen_at::text FROM runworker.run_host WHERE host=?", HOST_B).getFirst());
        }
    }

    /** The database was away for long, so every host looks silent. The one that has the publisher gets time to come back. */
    @Test
    void aWorkerThatJustCameBackCallsNoOtherHostLost() throws SQLException {
        RunCommand.ExecuteWorkRun build = silentPublicationOfB();
        HeartbeatLiveness back = hostAJustCameBack();

        fixture.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        back.clock = HeartbeatLivenessTest.at(Duration.ofSeconds(60));
        fixture.builds.recover();
        assertInstanceOf(RunResult.RunFailed.class, rowOf(build).terminal());
    }

    /** No host had a worker for hours, and an older one had claimed the permit. Host A is the first that is back. */
    private RunCommand.ExecuteWorkRun silentPublicationThatNamesNoHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = silentPublicationOfB();
        execute("UPDATE runworker.work_run SET published_on=NULL,publish_from='STORE',publisher_started_at=now() WHERE run_id=?",
                build.runId());
        fixture.runtime.isPublisherGone = true;
        return build;
    }

    /** Without the name of host A in the lease, or a drain of host A would wait for what only host B can say. */
    @Test
    void aWorkerThatJustCameBackLeavesAPublisherThatCanBeOnAnyHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = silentPublicationThatNamesNoHost();
        hostAJustCameBack();

        fixture.builds.recover();
        assertEquals("publishing", rowOf(build).state());
        assertFalse(runs.isUnsent(build.runId()), "host A owes nothing for it");

        b.arm.isPublisherHere = true;
        b.worker.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    @Test
    void aSteadyWorkerEndsAPublicationThatNoHostCanRead() throws SQLException {
        RunCommand.ExecuteWorkRun build = silentPublicationThatNamesNoHost();
        HeartbeatLiveness back = hostAJustCameBack();
        fixture.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        back.clock = HeartbeatLivenessTest.at(Duration.ofSeconds(60));
        fixture.builds.recover();
        assertTrue(failureOf(build).detail().contains("PUBLICATION_UNKNOWN"), failureOf(build).detail());
    }
}
