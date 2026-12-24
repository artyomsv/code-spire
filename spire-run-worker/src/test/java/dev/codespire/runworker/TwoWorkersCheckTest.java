package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Who may end a check when two workers read the same rows. */
@QuarkusTest
class TwoWorkersCheckTest extends TwoWorkersCase {

    private static final String FAILED = "check_failed";

    private void ends(RunCommand.VerifyWork check, Future<?> checking) throws Exception {
        fixture.runtime.live.get(check.attemptId()).countDown();
        checking.get(30, TimeUnit.SECONDS);
    }

    @Test
    void aSiblingsLiveCheckSurvivesRecovery() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        fixture.runtime.exitCode = 1;
        Future<?> checking = startsChecking(check);

        other.worker.checks.recover();
        other.worker.checks.recover();

        assertEquals(List.of(), fixture.runtime.removals);
        assertFalse(isReported(check));
        ends(check, checking);
        assertEquals(FAILED, reasonOf(check), "its own result stands");
    }

    @Test
    void aHeartbeatKeepsACheckAlive() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        assertTrue(lists(other.verifies, check), "the case this test is for");

        leases.heartbeat();

        assertFalse(lists(other.verifies, check));
    }

    @Test
    void aCrashedWorkersCheckIsEndedOnlyAfterTheStaleTime() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        change("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '23 hours' WHERE run_id=?", check.runId());

        other.worker.checks.recover();
        assertFalse(isReported(check));

        change("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '25 hours' WHERE run_id=?", check.runId());
        other.worker.checks.recover();
        assertEquals(COULD_NOT_RUN, reasonOf(check));
        assertEquals(List.of(check.attemptId()), fixture.runtime.removals);
    }

    /** The third worker's pass comes while the second one removes what the dead one left. */
    @Test
    void bothFindOneDeadCheckAndOneEndsIt() {
        Sibling third = new Sibling();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        assertTrue(lists(other.verifies, check) && lists(third.verifies, check));
        fixture.runtime.duringRemoval = attempt -> {
            assertFalse(third.verifies.takeOver(attempt), "it read the row before, and may not end it any more");
            third.worker.checks.recover();
        };

        other.worker.checks.recover();

        assertEquals(List.of(check.attemptId()), fixture.runtime.removals);
        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    @Test
    void aCheckTakenOverByAWorkerThatDiesIsJudgedAgain() {
        Sibling third = new Sibling();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        assertTrue(other.verifies.takeOver(check.attemptId()));

        third.worker.checks.recover();
        assertEquals(List.of(), fixture.runtime.removals, "the one that took it over lives");

        ownerIsDead(check.runId());
        third.worker.checks.recover();
        assertEquals(List.of(check.attemptId()), fixture.runtime.removals);
        assertTrue(third.worker.checked.containsKey(check.attemptId()));
    }

    /** The write of its result failed, for example. It knows that nobody works on it, so it waits for nothing. */
    @Test
    void aWorkerEndsItsOwnCheckThatNoThreadRuns() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);

        fixture.checks.recover();

        assertEquals(COULD_NOT_RUN, reasonOf(check));
        assertEquals(List.of(check.attemptId()), fixture.runtime.removals);
    }

    /** One list has 20 rows. A worker with as many checks in hand would never see the check of a dead one. */
    @Test
    void theChecksInHandDoNotHideAnotherOne() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        Set<UUID> inHand = new HashSet<>();
        for (int running = 0; running < 20; running++) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
            verifies.claim(check);
            inHand.add(check.attemptId());
        }
        RunCommand.VerifyWork left = HeldBuildFixture.checkOf(held);
        verifies.claim(left);

        List<UUID> listed = verifies.endable(RuntimeType.DOCKER, inHand).stream().map(RunCommand.VerifyWork::attemptId).toList();

        assertTrue(listed.contains(left.attemptId()));
        assertTrue(listed.stream().noneMatch(inHand::contains));
    }

    /** An older worker claimed it. */
    @Test
    void aRowWithNoOwnerIsJudgedByItsAge() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        change("UPDATE runworker.work_verify SET owner_id=NULL,owner_seen_at=NULL WHERE run_id=?", check.runId());

        other.worker.checks.recover();
        assertFalse(isReported(check));

        change("UPDATE runworker.work_verify SET created_at=now()-interval '2 days' WHERE run_id=?", check.runId());
        other.worker.checks.recover();
        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    /** It waited for an older check and was silent for so long that a sibling took its own check over. */
    @Test
    void anOwnerWhoseRowWasTakenMakesNothing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        leavesSomethingBehind(held);
        fixture.runtime.removalFails = false;
        RunCommand.VerifyWork newer = HeldBuildFixture.checkOf(held);
        fixture.runtime.duringRemoval = attempt -> {
            ownerIsDead(held.runId());
            assertTrue(other.verifies.takeOver(newer.attemptId()));
        };

        fixture.check(newer);

        assertEquals(List.of("check started", "check removed"), fixture.events, "both are of the older one");
        assertFalse(isReported(newer));
        assertTrue(other.verifies.isMine(newer.attemptId()));
    }

    @Test
    void anOwnerWhoseRowWasTakenDropsItsResult() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.exitCode = 1;
        Future<?> checking = startsChecking(check);
        ownerIsDead(held.runId());
        fixture.runtime.removalFails = true;
        other.worker.checks.recover();
        fixture.runtime.removalFails = false;

        ends(check, checking);

        assertEquals(COULD_NOT_RUN, reasonOf(check), "the result of the one that took it over");
        assertNotNull(resultOf(other.worker, check), "it was sent by the one that took it over");
        assertEquals(List.of(check.attemptId()), owedChecks(held), "nor may the first owner record the removal");
    }

    @Test
    void aRowThatCannotBeReadEndsNothing() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        other.verifies.dataSource = refusing();

        assertThrows(IllegalStateException.class, other.worker.checks::recover);

        assertEquals(List.of(), fixture.runtime.removals);
    }

    /** now() is when the claim began, and it may wait for the lock for longer than the stale time. */
    @Test
    void aCheckIsNotBornSilent() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<HeldClaim> claiming;
        try (LockHolder holder = new LockHolder(held)) {
            claiming = threads.submit(() -> verifies.claim(check));
            until(() -> holder.waiting() == 1);
            Thread.sleep(1_500);
        }

        assertTrue(claiming.get(30, TimeUnit.SECONDS).isClaimed());

        assertTrue(holds("owner_seen_at > created_at + interval '1 second'", check.attemptId()),
                "its sign of life is from before the wait");
    }

    /** The stale time would hold the check's place in the queue for ten minutes after each deployment. */
    @Test
    void aCheckThatAStoppedWorkerLeftIsEndedAtOnce() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        Future<?> checking = startsChecking(check);
        fixture.checks.registry.stop();
        ends(check, checking);
        assertFalse(isReported(check));

        other.worker.checks.recover();

        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    @Test
    void aStopDuringTheRemovalOfATakenOverCheckGivesItUp() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        fixture.runtime.duringRemoval = attempt -> other.worker.checks.registry.stop();

        other.worker.checks.recover();

        assertFalse(isReported(check), "an interrupted removal proves nothing");
        fixture.runtime.duringRemoval = attempt -> { };
        Sibling next = new Sibling();
        next.worker.checks.recover();
        assertNotNull(resultOf(next.worker, check), "the next worker does not wait for the stale time");
    }

    /** It lives and its heartbeat goes on, so a row that it kept would never be free for a worker that can end the check. */
    @Test
    void aWorkerThatCannotReachItsRuntimeGivesTheCheckUp() {
        Sibling third = new Sibling();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        fixture.runtime.listFails = true;
        assertThrows(IllegalStateException.class, other.worker.checks::recover);
        assertFalse(isReported(check));
        fixture.runtime.listFails = false;

        third.worker.checks.recover();

        assertEquals(List.of(check.attemptId()), fixture.runtime.removals);
        assertEquals(COULD_NOT_RUN, third.worker.reasonOf(check));
        assertFalse(isReported(check), "one worker reported it");
    }

    @Test
    void aWorkerThatLostItsCheckCannotGiveItUp() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        assertTrue(other.verifies.takeOver(check.attemptId()));

        verifies.giveUp(check.attemptId());

        assertTrue(other.verifies.isMine(check.attemptId()));
        assertFalse(verifies.isMine(check.attemptId()));
    }

    private boolean holds(String condition, UUID attempt) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_verify WHERE attempt_id=? AND " + condition)) {
            ps.setObject(1, attempt);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }
}
