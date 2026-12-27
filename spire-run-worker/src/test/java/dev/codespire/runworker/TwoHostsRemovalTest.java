package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A removal asks the daemon of one host, which may never answer. The users on that host wait for it, and no other host does. */
@QuarkusTest
class TwoHostsRemovalTest extends TwoHostsCase {

    /** Long enough for a free lock, and short for one that is never free. */
    private static final Duration SHORT = Duration.ofSeconds(5);

    /** What the other host could do while the daemon worked. */
    private final List<Boolean> others = new CopyOnWriteArrayList<>();

    private boolean isClaimedOn(HostWorker host, RunCommand.PublishWorkRun permit) {
        return host.stores.publications.attempt(permit, WaitLimit.of(SHORT)).isClaimed();
    }

    @Test
    void anotherHostPublishesDuringTheRemovalOfAGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        b.arm.duringDestroy = () -> others.add(isClaimedOn(a, permitOf(build)));

        new GuestUnits(b.worker.builds, b.arm).remove();

        assertEquals(List.of(true), others);
        assertEquals(List.of(HOST_A), hostsOfGuests(build.runId()), "the guest of host B is gone");
    }

    /** A claim of a check has no time limit of its own. */
    @Test
    void anotherHostChecksAndBuildsOnDuringTheRemovalOfAGuest() throws Exception {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        CountDownLatch removing = new CountDownLatch(1);
        CountDownLatch answers = new CountDownLatch(1);
        b.arm.duringDestroy = () -> {
            removing.countDown();
            HeldBuildFixture.await(answers);
        };
        Future<?> pass = threads.submit(() -> new GuestUnits(b.worker.builds, b.arm).remove());
        HeldBuildFixture.await(removing);
        try {
            Future<Boolean> next = threads.submit(() -> a.stores.runs.claim(fixture.retryOf(build)).isClaimed());
            assertTrue(next.get(SHORT.toSeconds(), TimeUnit.SECONDS));
            Future<Boolean> check = threads.submit(() -> a.stores.verifies.claim(HeldBuildFixture.checkOf(build)).isClaimed());
            check.get(SHORT.toSeconds(), TimeUnit.SECONDS); // Its answer is about the next build. That it comes is the case.
        } finally {
            answers.countDown();
        }
        pass.get(30, TimeUnit.SECONDS);
    }

    /** Else the removal would take the new publisher with the rest. */
    @Test
    void aUserOnTheSameHostWaitsForTheRemoval() throws Exception {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        // Nothing is left of that check. Else the claim would wait for it, and not for the removal.
        execute("UPDATE runworker.work_verify SET cleaned_at=now() WHERE run_id=?", build.runId());
        CountDownLatch removing = new CountDownLatch(1);
        CountDownLatch answers = new CountDownLatch(1);
        b.arm.duringDestroy = () -> {
            removing.countDown();
            HeldBuildFixture.await(answers);
        };
        Future<?> pass = threads.submit(() -> new GuestUnits(b.worker.builds, b.arm).remove());
        HeldBuildFixture.await(removing);
        Future<Boolean> claim;
        try {
            assertFalse(isClaimedOn(b, permitOf(build)), "the daemon has not answered");
            claim = threads.submit(() -> b.stores.publications.claim(permitOf(build)));
        } finally {
            answers.countDown();
        }

        assertTrue(claim.get(30, TimeUnit.SECONDS));
        pass.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()), "the new publisher has its row");
    }

    @Test
    void anotherHostTakesTheNextPermitWhileThePublisherOfTheLastOneIsRemoved() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        assertTrue(a.stores.publications.claim(permit));
        assertTrue(declined.giveBack(permit, null));

        a.worker.builds.declined.clearGivenBack(build.runId(),
                (binding, attempt) -> others.add(isClaimedOn(b, later(permit))));

        assertEquals(List.of(true), others);
        assertNotNull(text("permit_id", build.runId()), "the row has the permit of host B, and keeps it");
    }

    @Test
    void anotherHostPublishesWhileTheDiskIsRemoved() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();

        boolean isRecorded = a.disks.drop(build.runId(), () -> others.add(isClaimedOn(b, permitOf(build))));

        assertEquals(List.of(true), others);
        assertFalse(isRecorded, "a later pass or the release records it");
        assertNull(text("handoff_dropped_at", build.runId()));
    }

    @Test
    void anotherHostPublishesDuringAStop() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        HeldStops stops = new HeldStops();
        stops.dataSource = dataSource;
        stops.host = b.stores.runs.host;

        assertTrue(stops.whileUnused(build.runId(), Duration.ofDays(1), () -> others.add(isClaimedOn(a, permitOf(build)))));

        assertEquals(List.of(true), others);
    }

    /** No other namespace uses its builds, so there one lock is for all. */
    @Test
    void aHostThatKeepsItsUnitsLocksTheBuildItself() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        fixture.runtime.isUnitKept = true;

        BuildTransaction.committed(dataSource, c -> {
            HeldBuildRows.lockForRemoval(c, a.stores.runs.host, build.runId());
            return others.add(BuildTransaction.underTheLock(dataSource, build.runId(), other -> true));
        });

        assertEquals(List.of(false), others);
    }

    /** A worker with the old name of this host runs a check, and no row says that it is on this daemon. */
    private UUID checkUnderTheOldName(RunCommand.ExecuteWorkRun build) {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        assertTrue(a.stores.verifies.claim(check).isClaimed());
        fixture.runtime.checksHere.add(check.attemptId());
        return check.attemptId();
    }

    /** It begins after the rows were read, which alone would keep the guest. Then only the daemon knows of it. */
    @Test
    void aGuestStaysWhileACheckUnderAnotherNameRunsOnItsDaemon() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        HostWorker renamed = hostOn(fixture.runtime, "TEST-host-a2");
        RunCommand.VerifyWork ended = HeldBuildFixture.checkOf(build);
        fixture.runtime.passes.add(ended.attemptId());
        renamed.worker.check(ended);
        fixture.runtime.isCheckpointHere = false;
        // With a limit: a removal that kept out this claim would wait for it for ever.
        fixture.runtime.beforeTheCheckpoint = () -> assertDoesNotThrow(
                () -> threads.submit(() -> checkUnderTheOldName(build)).get(SHORT.toSeconds(), TimeUnit.SECONDS));

        new GuestUnits(renamed.worker.builds, renamed.arm).remove();
        assertEquals(1, fixture.runtime.checksHere.size(), "the case this test is for");
        assertEquals(0, removalsOn(renamed));

        fixture.runtime.beforeTheCheckpoint = () -> { };

        execute("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '2 days' WHERE run_id=?", build.runId());
        new GuestUnits(renamed.worker.builds, renamed.arm).remove();
        assertEquals(1, removalsOn(renamed), "its worker is gone");
    }

    /** Its containers would go with the disk, and a check that is killed says that the code is bad. */
    @Test
    void aDiskStaysWhileACheckUnderAnotherNameRunsOnItsDaemon() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        HostWorker renamed = hostOn(fixture.runtime, "TEST-host-a2");
        FakeStoredBuilds stored = (FakeStoredBuilds) renamed.worker.builds.stored;
        stored.answer = StoreAnswer.THERE;
        stored.owedDrops = List.of(build.runId());
        fixture.runtime.freesDisks = true;
        UUID check = checkUnderTheOldName(build);

        new StoredWork(renamed.worker.builds).dropFromDisk(renamed.arm);
        assertEquals(List.of(), stored.dropped);

        fixture.runtime.checksHere.remove(check);
        new StoredWork(renamed.worker.builds).dropFromDisk(renamed.arm);
        assertEquals(List.of(build.runId()), stored.dropped);
    }

    @Test
    void aBuildStaysWhileACheckUnderAnotherNameRunsOnItsDaemon() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        HostWorker renamed = hostOn(fixture.runtime, "TEST-host-a2");
        UUID check = checkUnderTheOldName(build);

        renamed.removals.retired(build.runId(), build.work().publicationKey());
        assertEquals(0, removalsOn(renamed));
        renamed.worker.builds.publish(permitOf(build));
        assertEquals(0, removalsOn(renamed), "its cleanup is owed");
        assertNull(text("released_at", build.runId()));

        fixture.runtime.checksHere.remove(check);
        renamed.removals.published(rowOf(build));
        assertEquals(1, removalsOn(renamed));
    }
}
