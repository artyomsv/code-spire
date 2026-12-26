package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A stored build of host A that host B publishes, and what happens when host B does not come back. */
@QuarkusTest
class TwoHostsPublicationTest extends TwoHostsCase {

    /** One stale time is a minute here, so another host waits for 12 minutes. */
    private static Instant horizon() {
        return Instant.now().minusSeconds(60);
    }

    /** Host B claimed a permit, and its worker died. */
    private RunCommand.PublishWorkRun claimedOnB(RunCommand.ExecuteWorkRun build) {
        RunCommand.PublishWorkRun permit = permitOf(build);
        assertTrue(b.stores.publications.claim(permit));
        b.stores.leases.preserve(build.runId());
        return permit;
    }

    private void isSilentFor(String runId, int rowMinutes, int leaseMinutes) throws SQLException {
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '" + rowMinutes + " minutes' WHERE run_id=?", runId);
        execute("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '" + leaseMinutes + " minutes' WHERE run_id=?", runId);
    }

    /** Host A asked for no publisher and removed nothing. */
    private void assertHostADidNothing() {
        assertEquals(List.of(), fixture.runtime.mayBeMade);
        assertEquals(List.of(), fixture.events);
    }

    @Test
    void aHostDoesNotEndThePublicationOfAnotherHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = claimedOnB(build);
        assertTrue(places.starts(permit, () -> true));
        assertEquals(HOST_B, text("published_on", build.runId()));

        fixture.builds.recover();

        assertEquals("publishing", rowOf(build).state());
        assertHostADidNothing();
    }

    @Test
    void anotherHostPublishesAndTheHolderReleases() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();

        b.worker.builds.publish(permitOf(build));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertNull(text("released_at", build.runId()), "its disk is on host A");

        fixture.builds.recover();
        assertNotNull(text("released_at", build.runId()));
        assertEquals(1, removalsOn(a));

        b.worker.builds.recover();
        assertEquals(1, removalsOn(b));
        assertEquals(List.of(), hostsOfGuests(build.runId()));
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

    /** Its disk was never dropped: the release removed it with the rest. */
    @Test
    void aBuildThatItsOwnHostPublishedAndReleasedLeavesNoGuestRow() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        fixture.builds.publish(permitOf(build));
        assertNotNull(text("released_at", build.runId()));
        assertEquals(List.of(HOST_A), hostsOfGuests(build.runId()));

        fixture.builds.recover();

        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    /** Host A may be gone for ever. Nothing of the build is there. */
    @Test
    void anotherHostPublishesAndReleases() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        isDropped(build.runId());

        b.worker.builds.publish(permitOf(build));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertNotNull(text("released_at", build.runId()));
    }

    /** The row is there before the first container, so nothing depends on the worker that claimed. */
    @Test
    void aWorkerThatDiedAfterItsClaimLeavesAGuestRowThatTheNextOneClears() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        claimedOnB(build);
        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()));

        hostOn(b.arm, "TEST-host-b").worker.builds.recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(List.of("published with 0 checks", "destroyed with 0 checks"), b.arm.events);
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    /** What its publisher did is still read from it. */
    @Test
    void aGuestIsNotRemovedWhileItsPublicationIsOpen() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        claimedOnB(build);

        new GuestUnits(b.worker.builds, b.arm).remove();
        assertEquals(0, removalsOn(b));

        runs.terminal(superseded(build));
        new GuestUnits(b.worker.builds, b.arm).remove();
        assertEquals(1, removalsOn(b));
    }

    @Test
    void aDroppedBuildThatItsOwnHostPublishedIsStillRemovedThereAfterAnotherHostReleasedIt() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        isDropped(build.runId());
        fixture.runtime.duringDestroy = () -> {
            throw new IllegalStateException("TEST daemon refused");
        };
        fixture.builds.publish(permitOf(build));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());

        b.worker.builds.recover();
        assertNotNull(text("released_at", build.runId()), "its disk is gone, so any host may record that");
        assertEquals(List.of(HOST_A), hostsOfGuests(build.runId()));

        fixture.runtime.duringDestroy = () -> { };
        fixture.events.clear();
        fixture.builds.recover();
        assertEquals(1, removalsOn(a), "its publisher had the forge credential");
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    /** The row names one host only, and the next permit names host A. */
    @Test
    void aPublisherThatWasGivenBackIsRemovedAfterAnotherHostTookTheNextPermit() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        b.arm.publisher = mayStart -> "{\"event\":\"failed\",\"cause\":\"STORE_UNAVAILABLE\",\"detail\":\"TEST\"}";
        b.arm.takesBack = attempt -> {
            throw new IllegalStateException("TEST daemon refused");
        };
        b.worker.builds.publish(permit);
        assertEquals("ready", rowOf(build).state());

        fixture.builds.publish(later(permit));
        assertEquals(HOST_A, text("published_on", build.runId()));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());

        b.worker.builds.recover();
        assertEquals(1, removalsOn(b));
    }

    @Test
    void aPublicationOfALostHostThatWasStartedEndsAndTheHolderReleases() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        assertTrue(places.starts(claimedOnB(build), () -> true));
        isSilentFor(build.runId(), 13, 13);

        fixture.builds.recover();

        assertTrue(failureOf(build).detail().contains("PUBLICATION_UNKNOWN"), failureOf(build).detail());
        assertNull(failureOf(build).facts().pushed(), "the page must not say that nothing was pushed");
        assertItsEndIsReportedAndTheHolderReleases(build);
    }

    @Test
    void aPublicationOfALostHostThatWasNotStartedEndsAndTheHolderReleases() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        claimedOnB(build);
        isSilentFor(build.runId(), 13, 13);

        fixture.builds.recover();

        assertEquals("PUBLISHER_FAILED", failureOf(build).cause());
        assertEquals(Boolean.FALSE, failureOf(build).facts().pushed());
        assertItsEndIsReportedAndTheHolderReleases(build);
    }

    private void assertItsEndIsReportedAndTheHolderReleases(RunCommand.ExecuteWorkRun build) throws SQLException {
        assertHostADidNothing();
        assertTrue(fixture.reported.contains(failureOf(build)));
        endedLongAgo(build.runId());
        a.retention.sweep();
        assertNotNull(text("released_at", build.runId()));
        assertEquals(1, removalsOn(a));

        b.worker.builds.recover(); // Host B is back.
        assertEquals(1, removalsOn(b));
    }

    /** Neither the row nor the lease alone is enough. */
    @Test
    void aSilentPublicationIsNotEndedBeforeTheLongTime() throws SQLException {
        for (int[] minutes : new int[][] {{11, 11}, {13, 11}, {11, 13}}) {
            RunCommand.ExecuteWorkRun build = stored();
            claimedOnB(build);
            isSilentFor(build.runId(), minutes[0], minutes[1]);

            fixture.builds.recover();

            assertEquals("publishing", rowOf(build).state(), minutes[0] + " and " + minutes[1] + " minutes");
        }
        assertHostADidNothing();
    }

    /** The list is minutes old when the end is written, so the silence is asked again there. */
    @Test
    void aHostThatComesBackBeforeTheEndKeepsItsPublication() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        claimedOnB(build);
        WorkRunStore.Held listed = rowOf(build);
        isSilentFor(build.runId(), 13, 0);

        new LostPublication(fixture.builds).end(listed, horizon());

        assertEquals("publishing", rowOf(build).state());
    }

    /** Its recovery takes the lease under this lock. */
    @Test
    void theEndWaitsForWhoeverHasTheBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        claimedOnB(build);
        isSilentFor(build.runId(), 13, 13);

        try (LockHolder recovery = new LockHolder(build)) {
            new LostPublication(fixture.builds).end(rowOf(build), horizon());
            assertEquals("publishing", rowOf(build).state());
        }
    }

    @Test
    void aThreadThatComesBackStartsNoPublisherAfterTheEnd() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = claimedOnB(build);
        isSilentFor(build.runId(), 13, 13);

        fixture.builds.recover();

        assertEquals("finished", rowOf(build).state());
        assertFalse(b.worker.builds.places.starts(permit, () -> true));
    }

    /** The result says that nothing was pushed, and the publisher starts between the look and the write. */
    @Test
    void aMarkThatComesMeanwhileRefusesTheEndThatSaysNothingWasPushed() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = claimedOnB(build);
        isSilentFor(build.runId(), 13, 13);
        LostPublication.Claimed unstarted = new LostPublication.Claimed(rowOf(build), false);
        assertTrue(places.starts(permit, () -> true));

        assertFalse(places.endsLost(unstarted, new byte[] {1}, horizon()));
        assertEquals("publishing", rowOf(build).state());
    }

    /** A namespace cannot publish the build of another one, so it says nothing about it. */
    @Test
    void aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        claimedOnB(build);
        isSilentFor(build.runId(), 13, 13);
        assertTrue(isListedOn(a, build));

        fixture.runtime.isUnitKept = true;

        assertFalse(isListedOn(a, build));
    }

    private boolean isListedOn(HostWorker host, RunCommand.ExecuteWorkRun build) {
        return host.stores.runs.unfinished(horizon()).stream().anyMatch(held -> held.execution().runId().equals(build.runId()));
    }
}
