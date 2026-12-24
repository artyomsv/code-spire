package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The watchdog of one worker, and the checks and publications of held builds that another one works on. */
@QuarkusTest
class TwoWorkersWatchdogTest extends TwoWorkersCase {

    private final CountDownLatch stopping = new CountDownLatch(1);

    private final CountDownLatch mayStop = new CountDownLatch(1);

    @AfterEach
    void letEveryStopEnd() {
        mayStop.countDown();
    }

    private List<String> stopped() {
        return fixture.runtime.cancelled.stream().map(RunHandle::runId).toList();
    }

    /** The sweep of the sibling is in the middle of its stop when this returns. */
    private Future<?> sweepsAndHangs() {
        fixture.runtime.duringStop = () -> {
            stopping.countDown();
            HeldBuildFixture.await(mayStop);
        };
        Future<?> sweeping = threads.submit(other.watchdog::sweep);
        HeldBuildFixture.await(stopping);
        return sweeping;
    }

    private void endsTheStop(Future<?> sweeping) throws Exception {
        mayStop.countDown();
        sweeping.get(30, TimeUnit.SECONDS);
    }

    @Test
    void aSiblingsCheckSurvivesTwoSweeps() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        Future<?> checking = startsChecking(check);

        other.watchdog.sweep();
        other.watchdog.sweep();

        assertEquals(List.of(), stopped());
        fixture.runtime.live.get(check.attemptId()).countDown();
        checking.get(30, TimeUnit.SECONDS);
    }

    /** The recovery takes it over and answers for it. A kill before that would leave the check to end as a failure. */
    @Test
    void aCheckOfASilentWorkerIsStoppedOnlyAfterItsRecovery() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());

        other.watchdog.sweep();
        assertEquals(List.of(), stopped());

        other.worker.checks.recover();
        other.watchdog.sweep();
        assertEquals(List.of(check.runId()), stopped());
    }

    /** Every worker that is left has the build lane off, so nobody takes the check over. */
    @Test
    void aCheckThatNobodyEndsIsStopped() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        change("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '11 days' WHERE run_id=?", check.runId());
        other.watchdog.sweep();
        assertEquals(List.of(), stopped());

        change("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '13 days' WHERE run_id=?", check.runId());
        other.watchdog.sweep();

        assertEquals(List.of(check.runId()), stopped());
    }

    @Test
    void aCheckThatIsClaimedDuringTheStopWaitsForIt() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        fixture.runtime.passes.add(check.attemptId());
        Future<?> sweeping = sweepsAndHangs();

        Future<?> checking = threads.submit(() -> fixture.check(check));
        until(() -> waitingFor(check.runId()) == 1);
        assertEquals(List.of(), fixture.events, "nothing of it may start under the stop");
        endsTheStop(sweeping);

        checking.get(30, TimeUnit.SECONDS);
        assertTrue(resultOf(fixture, check).verification().passed());
    }

    @Test
    void aPermitThatIsClaimedDuringTheStopWaitsForIt() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        Future<?> sweeping = sweepsAndHangs();

        Future<Boolean> claiming = threads.submit(() -> publications.claim(HeldBuildFixture.permitOf(held)));
        until(() -> waitingFor(held.runId()) == 1);
        assertFalse(claiming.isDone());
        endsTheStop(sweeping);

        assertTrue(claiming.get(30, TimeUnit.SECONDS));
    }

    /** The sweep read no lease and then asked the arm. */
    @Test
    void aPublicationThatBeganAfterTheLeaseWasReadIsNotStopped() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.runtime.beforeTheHold = () -> assertTrue(publications.claim(HeldBuildFixture.permitOf(held)));

        other.watchdog.sweep();

        assertEquals("publishing", rowOf(held).state(), "the case this test is for");
        assertEquals(List.of(), stopped());
    }

    /** Its worker could not read the end of its publisher, which may still push. The recovery takes it back in seconds. */
    @Test
    void aPublicationWhoseLeaseIsPreservedIsNotStopped() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(publications.claim(HeldBuildFixture.permitOf(held)));
        leases.preserve(held.runId());

        other.watchdog.sweep();

        assertEquals(List.of(), stopped());
    }

    /** Its worker died. The publisher goes on without it and may push, also after the lease is stale. */
    @Test
    void aPublicationOfADeadWorkerIsNotStopped() {
        RunCommand.ExecuteWorkRun held = publishedByADeadWorker();

        other.watchdog.sweep();

        assertEquals("publishing", rowOf(held).state(), "the case this test is for");
        assertEquals(List.of(), stopped());
    }

    /** Another worker took the lease after the sweep had read it. The build itself is not published. */
    @Test
    void aBuildWhoseLeaseWasTakenAfterTheReadIsNotStopped() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.runtime.beforeTheHold = () -> assertTrue(leases.take(held.runId()));

        other.watchdog.sweep();

        assertEquals("ready", rowOf(held).state(), "the case this test is for");
        assertEquals(List.of(), stopped());
    }

    @Test
    void aRecoveredPublicationWaitsForTheLock() throws Exception {
        RunCommand.ExecuteWorkRun held = publishedByADeadWorker();
        Instant horizon = Instant.now().minus(Duration.ofDays(1));
        try (LockHolder holder = new LockHolder(held)) {
            assertFalse(runs.claimPublicationRecovery(held.runId(), horizon), "the next pass asks again");
            assertEquals(0, holder.waiting());
        }

        assertTrue(runs.claimPublicationRecovery(held.runId(), horizon));
    }

    private RunCommand.ExecuteWorkRun publishedByADeadWorker() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(publications.claim(HeldBuildFixture.permitOf(held)));
        change("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '2 days' WHERE run_id=?", held.runId());
        return held;
    }

    @Test
    void aBusyLockLeavesTheUnitToTheNextSweep() throws Exception {
        RunCommand.ExecuteWorkRun busy = fixture.waiting();
        RunCommand.ExecuteWorkRun next = fixture.waiting();
        try (LockHolder holder = new LockHolder(busy)) {
            other.watchdog.sweep();
            assertEquals(0, holder.waiting(), "the sweep does not wait for as long as the lock is taken");
        }

        assertEquals(List.of(next.runId()), stopped());
    }

    @Test
    void aReadThatFailsStopsNothing() {
        fixture.waiting();
        other.watchdog.stops.dataSource = refusing();

        other.watchdog.sweep();

        assertEquals(List.of(), stopped());
    }
}
