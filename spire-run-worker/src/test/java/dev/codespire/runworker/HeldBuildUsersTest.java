package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Whoever was let in to a held build ends the checks in its way first, and does nothing when it cannot. */
@QuarkusTest
class HeldBuildUsersTest extends HeldBuildCase {

    @Test
    void aRetryEndsTheCheckOfTheBuildItStartsFromFirst() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        endsTheCheckFirst(held, fixture.retryOf(held));
    }

    @Test
    void aLaterPlanStepEndsTheCheckOfTheStepBeforeItFirst() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        endsTheCheckFirst(held, fixture.retryOf(held).requiringCheckpoint());
    }

    private void endsTheCheckFirst(RunCommand.ExecuteWorkRun held, RunCommand.ExecuteWorkRun next) throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(check);

        fixture.build(next);

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "launched with 0 checks", "destroyed with 0 checks"),
                fixture.events);
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(check));
        assertFalse(fixture.checks.registry.isExecuting(held.runId()));
    }

    /** Its row is committed and it has made nothing, so a retry that looked for objects only would see none and start. */
    @Test
    void aRetryWaitsForACheckThatHasClaimedAndMadeNothingYet() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.beforeTheFirstObject = new CountDownLatch(1);
        Future<?> checking = threads.submit(() -> fixture.check(check));
        HeldBuildFixture.await(fixture.checkClaimed);
        Future<?> retrying = threads.submit(() -> fixture.build(fixture.retryOf(held)));
        until(() -> fixture.runtime.removals.size() > 1);
        assertEquals(List.of(), fixture.events, "the retry must not start while the check may still make a pod");

        fixture.beforeTheFirstObject.countDown();

        retrying.get(30, TimeUnit.SECONDS);
        checking.get(30, TimeUnit.SECONDS);
        assertEquals("launched with 0 checks", fixture.events.get(2), fixture.events.toString());
    }

    @Test
    void aNewCheckEndsAnOlderCheckOfTheSameBuildFirst() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork older = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(older);
        RunCommand.VerifyWork newer = HeldBuildFixture.checkOf(held);
        fixture.runtime.passes.add(newer.attemptId());

        fixture.check(newer);

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "check started", "check removed"), fixture.events);
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(older));
        assertTrue(fixture.checked.get(newer.attemptId()).verification().passed());
        assertEquals(List.of(), owedChecks(held), "each check that was removed is recorded as removed");
    }

    @Test
    void aCheckAndARetryOfAnotherBuildDoNotAffectEachOther() throws Exception {
        RunCommand.ExecuteWorkRun checkedBuild = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(checkedBuild);
        startsChecking(check);

        fixture.build(fixture.retryOf(fixture.waiting()));

        assertTrue(fixture.runtime.live.containsKey(check.attemptId()), "the other build's check runs on");
        assertEquals(List.of("check started", "launched with 1 checks", "destroyed with 1 checks"), fixture.events);
        assertNull(fixture.checked.get(check.attemptId()));
    }

    @Test
    void aBuildCreatesNothingWhenTheCheckCannotBeEnded() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        startsChecking(HeldBuildFixture.checkOf(held));
        fixture.runtime.removalFails = true;
        limit = Duration.ofMillis(200);
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        fixture.build(retry);

        assertEquals("RUNTIME_UNAVAILABLE", failureOf(retry).cause());
        assertEquals(HeldBuildUsers.IN_USE, failureOf(retry).detail());
        assertEquals(List.of("check started"), fixture.events, "no unit is created");
        assertEquals("ready", rowOf(held).state(), "the held build still waits");
    }

    /** The wait can be minutes, and until the launch there is no unit that the cancel could stop. */
    @Test
    void aBuildThatIsCancelledWhileItWaitsIsNotLaunched() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        isNotLaunched(held, retry, () -> claims.claim(retry.runId(), RunDispatcher.CANCEL_SLOT));
    }

    @Test
    void aBuildThatIsRevokedWhileItWaitsIsNotLaunched() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        isNotLaunched(held, retry, () -> runs.revoke(new RunCommand.HoldWorkRun(retry.runId(), retry.work())));
    }

    private void isNotLaunched(RunCommand.ExecuteWorkRun held, RunCommand.ExecuteWorkRun retry, Runnable stop)
            throws Exception {
        Future<?> checking = startsChecking(HeldBuildFixture.checkOf(held));
        fixture.runtime.duringRemoval = attempt -> stop.run();

        fixture.build(retry);

        checking.get(30, TimeUnit.SECONDS);
        assertEquals("CANCELLED", failureOf(retry).cause());
        assertEquals(List.of("check started", "check removed"), fixture.events, "no unit is created");
        assertEquals("ready", rowOf(held).state());
    }

    /** The first retry could not remove what the check left, and failed. It must not be the last one that knows of it. */
    @Test
    void aRemovalThatFailedIsTriedAgainByTheNextRetry() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = leavesSomethingBehind(held);
        limit = Duration.ofMillis(200);
        RunCommand.ExecuteWorkRun first = fixture.retryOf(held);
        fixture.build(first);
        assertEquals(HeldBuildUsers.IN_USE, failureOf(first).detail());
        assertEquals(List.of(check.attemptId()), owedChecks(held));
        fixture.runtime.removalFails = false;
        limit = HeldBuildUsers.LIMIT;

        fixture.build(fixture.retryOf(held));

        assertEquals(List.of("check started", "check removed", "launched with 0 checks", "destroyed with 0 checks"),
                fixture.events);
        assertEquals(List.of(), owedChecks(held));
    }

    /** A removal that has started is not interrupted; when it ends after the limit, its caller has given up. */
    @Test
    void aRemovalThatEndsAfterTheLimitIsNoSuccess() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = leavesSomethingBehind(held);
        fixture.runtime.removalFails = false;
        fixture.runtime.duringRemoval = attempt -> sleep(Duration.ofMillis(1500));

        assertFalse(users.end(held.runId(), List.of(check.attemptId()), Duration.ofSeconds(1)));

        assertEquals("check removed", fixture.events.getLast(), "the case this test is for");
        assertEquals(List.of(), owedChecks(held), "it is gone, so nobody has to remove it again");
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aLimitThatIsOverEndsNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));

        assertFalse(users.endChecks(held.runId(), Duration.ofSeconds(-1)));
        assertEquals(List.of(), fixture.runtime.removals);
    }

    /** A permit that ended during the look can publish nothing, so its check must live. */
    @Test
    void aCheckLivesWhenTheLookAtItTookTheLastOfTheTime() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        verifies.claim(check);
        Future<Boolean> ending;
        try (Connection c = dataSource.getConnection(); Statement table = c.createStatement()) {
            c.setAutoCommit(false);
            table.execute("LOCK TABLE runworker.work_verify IN ACCESS EXCLUSIVE MODE");
            ending = threads.submit(() -> users.end(held.runId(), List.of(check.attemptId()), Duration.ofMillis(500)));
            sleep(Duration.ofSeconds(2));
            c.rollback();
        }

        assertFalse(ending.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(), fixture.runtime.removals);
    }

    /** An arm makes the prepare pod, with the forge's credential, before it asks whether it may go on. */
    @Test
    void aCheckOfABuildThatIsRevokedWhileItWaitsMakesNothing() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        makesNothing(held, () -> runs.revoke(new RunCommand.HoldWorkRun(held.runId(), held.work())));
    }

    @Test
    void aCheckOfABuildThatIsCancelledWhileItWaitsMakesNothing() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        makesNothing(held, () -> claims.claim(held.runId(), RunDispatcher.CANCEL_SLOT));
    }

    /**
     * A worker of another arm cannot see the build's objects, so a removal that finds none proves nothing. The check names no
     * host, as one of an older worker: then the arm of its build decides.
     */
    @Test
    void aWorkerOfAnotherArmLeavesTheRemovalOwed() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = leavesSomethingBehind(held);
        fixture.runtime.removalFails = false;
        execute("UPDATE runworker.work_run SET held_by='TEST-another-arm' WHERE run_id=?", held.runId());
        execute("UPDATE runworker.work_verify SET ran_on=NULL WHERE run_id=?", held.runId());

        assertTrue(users.end(held.runId(), List.of(check.attemptId()), Duration.ofSeconds(30)));

        assertEquals(List.of(check.attemptId()), owedChecks(held));
    }

    private void makesNothing(RunCommand.ExecuteWorkRun held, Runnable stop) throws Exception {
        Future<?> checking = startsChecking(HeldBuildFixture.checkOf(held));
        fixture.runtime.duringRemoval = attempt -> stop.run();
        RunCommand.VerifyWork newer = HeldBuildFixture.checkOf(held);

        fixture.check(newer);

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed"), fixture.events);
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(newer));
    }

    @Test
    void aRemovalThatIsOwedWaitsForTheCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));
        runs.retire(held.runId(), superseded(held));
        limit = Duration.ofMillis(100);

        fixture.builds.recover();

        assertEquals(List.of(), fixture.events, "the disk is not removed under a check");
        assertTrue(owesItsRelease(held), "the removal stays owed");
    }

    @Test
    void recoveryEndsTheCheckOfARetiredBuildAndThenRemovesItsDisk() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(check);
        runs.retire(held.runId(), superseded(held));
        assertTrue(owesItsRelease(held));

        fixture.builds.recover();

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "destroyed with 0 checks"), fixture.events);
        assertFalse(owesItsRelease(held), "the removal is recorded");
    }

    private boolean owesItsRelease(RunCommand.ExecuteWorkRun held) {
        return runs.awaitingRelease().stream().anyMatch(row -> row.execution().runId().equals(held.runId()));
    }

    /** A check that this database does not know, or that is recorded as removed, has nothing to remove. */
    @Test
    void aCheckThatIsRecordedAsRemovedIsNotRemovedAgain() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        assertTrue(users.end(held.runId(), List.of(UUID.randomUUID()), Duration.ofSeconds(30)));
        assertEquals(List.of(), fixture.runtime.removals);
    }
}
