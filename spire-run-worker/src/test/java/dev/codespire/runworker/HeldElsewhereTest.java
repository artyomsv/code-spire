package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;

/** A command for a build of host A comes to host B (artyomsv/code-spire#680). */
@QuarkusTest
class HeldElsewhereTest extends HeldElsewhereCase {

    /** Before: "checkpoint missing", of a build that is there. */
    @Test
    void aCheckGoesBackAndRunsOnTheRightHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build).endingAt(Instant.now().plusSeconds(600));

        assertGivenBack(check, build, HOST_A);
        assertDoneOnA(check);
    }

    /** Before: CHECKPOINT_MISSING, which ends the plan. */
    @Test
    void aPlanStepGoesBackAndRunsOnTheRightHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        RunCommand.ExecuteWorkRun step = stepAfter(build);

        assertGivenBack(step, build, HOST_A);
        assertDoneOnA(step);
    }

    /** The same step is sent again after this, and a second copy of the answer must not take that one back. */
    @Test
    void theAnswerSaysToWhichSendOfAStepItBelongs() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        RunCommand.ExecuteWorkRun step = stepAfter(build).sentAt(Instant.EPOCH.plusSeconds(680));

        assertGivenBack(step, build, HOST_A);

        assertEquals(step.dispatchedAt(), ((RunWorkHeldElsewhere) b.worker.reported.getFirst()).dispatchedAt());
    }

    /** Before: it started from the base and said nothing. */
    @Test
    void aRetryGoesBackAndRunsOnTheRightHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(build);

        assertGivenBack(retry, build, HOST_A);
        assertDoneOnA(retry);
    }

    /** The orchestrator would count its slot for minutes after it left the list. */
    @Test
    void theGivenBackCommandIsNeverListed() throws SQLException {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());

        b.gets(check);
        assertEquals(List.of(), b.listed);

        a.arm.passes.add(check.attemptId());
        a.gets(check);
        assertEquals(List.of(List.of(check.attemptId().toString()), List.of()), a.listed, "guards the guard");
    }

    @Test
    void aStoredDockerBuildIsTakenByAnyDockerHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        b.arm.passes.add(check.attemptId());
        b.gets(check);
        assertTrue(b.worker.checked.containsKey(check.attemptId()));

        RunCommand.ExecuteWorkRun retry = fixture.retryOf(build);
        b.gets(retry);
        assertTrue(runs.find(retry.runId()).isPresent());
        assertEquals(List.of(), givenBackBy(b));
    }

    /** Host A still has the whole disk, and reads that. */
    @Test
    void aBuildWhoseObjectIsGoneGoesToTheHostThatHasItsDisk() throws SQLException {
        for (StoreAnswer answer : List.of(StoreAnswer.MISSING, StoreAnswer.NO_ANSWER)) {
            storeOf(b).answer = answer;
            RunCommand.ExecuteWorkRun build = stored();

            assertGivenBack(HeldBuildFixture.checkOf(build), build, HOST_A);
            assertGivenBack(stepAfter(build), build, HOST_A);
            assertGivenBack(fixture.retryOf(build), build, HOST_A);
        }
    }

    /** A worker that never heard of the store would get no answer from it. */
    @Test
    void theStoreOfTheCommandIsLearnedBeforeItIsAsked() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        dev.codespire.contract.store.SealedBuildStore store =
                new dev.codespire.contract.store.SealedBuildStore(FakeStoredBuilds.STORE, 1, "TEST-ciphertext");
        storeOf(b).answer = StoreAnswer.MISSING;

        b.gets(HeldBuildFixture.checkOf(build).withStore(store));
        b.gets(fixture.retryOf(build).withStartStore(store));

        assertEquals(List.of(store, store), storeOf(b).learned);
    }

    /** Then the object was the only copy. The publisher or the check says what became of it. */
    @Test
    void afterTheDropAMissingObjectIsALostBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        isDropped(build.runId());
        storeOf(b).answer = StoreAnswer.MISSING;
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        b.arm.passes.add(check.attemptId());

        b.gets(check);

        assertTrue(b.worker.checked.containsKey(check.attemptId()));
        assertEquals(List.of(), givenBackBy(b));
    }

    @Test
    void anotherArmAndAnotherNamespaceGiveItBack() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        execute("UPDATE runworker.work_run SET held_by='KUBERNETES',held_on='kubernetes:TEST-runs' WHERE run_id=?", build.runId());
        assertGivenBack(HeldBuildFixture.checkOf(build), build, "kubernetes:TEST-runs");

        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", build.runId());
        assertGivenBack(HeldBuildFixture.checkOf(build), build, "kubernetes");

        RunCommand.ExecuteWorkRun other = stored();
        b.arm.isUnitKept = true; // As in a namespace: what is left of the unit there is needed too.
        assertGivenBack(HeldBuildFixture.checkOf(other), other, HOST_A);
    }

    /** Before: the number made it the newest place, and only the old host was left of a whole arm. */
    @Test
    void anotherArmGivesNoNumberOnceTheDiskIsDropped() throws SQLException {
        for (boolean isDropped : List.of(false, true)) {
            RunCommand.ExecuteWorkRun build = stored();
            execute("UPDATE runworker.work_run SET held_by='KUBERNETES',held_on='kubernetes:TEST-runs',handoff_dropped_at="
                    + (isDropped ? "now()" : "NULL") + " WHERE run_id=?", build.runId());
            assertGivenBack(HeldBuildFixture.checkOf(build), build, "kubernetes:TEST-runs");
            assertEquals(isDropped, ((RunWorkHeldElsewhere) b.worker.reported.getFirst()).placeOrder() == null);
        }
    }

    /** The broker gives it a second time, and the first worker has it. */
    @Test
    void aClaimedCommandIsNotGivenBackAgain() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        for (RunCommand command : List.of(HeldBuildFixture.checkOf(build), fixture.retryOf(build))) {
            assertTrue(claims.claim(command.runId(), slotOf(command)));

            assertTrue(b.gets(command).acked);

            assertEquals(List.of(), givenBackBy(b));
            assertEquals(List.of(), b.arm.events);
        }
    }

    /** It would wait in the line for host A, only to be answered there. */
    @Test
    void aCancelledStepIsAnsweredByAnyHost() throws SQLException {
        RunCommand.ExecuteWorkRun step = stepAfter(fixture.waiting());
        assertTrue(claims.claim(step.runId(), RunDispatcher.CANCEL_SLOT));

        assertTrue(b.gets(step).acked);

        assertEquals("CANCELLED", failureOf(step).cause());
        assertEquals(List.of(), givenBackBy(b));
        assertEquals(List.of(), b.arm.events);
    }

    /** The answers of the broker, by the number of the try; what was acknowledged is looked at in each one. */
    private RunDispatcherTest.Delivery whileTheBrokerSays(IntPredicate isTaken, List<Boolean> ackedBefore) {
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(new ArrayList<>());
        b.stores.elsewhere.pause = Duration.ZERO;
        b.stores.elsewhere.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                ackedBefore.add(delivery.acked);
                return isTaken.test(ackedBefore.size());
            }
        };
        b.dispatcher.onCommand(delivery.of(HeldBuildFixture.checkOf(fixture.waiting()))).toCompletableFuture().join();
        return delivery;
    }

    @Test
    void isNotAcknowledgedBeforeTheBrokerHasTheAnswer() {
        List<Boolean> ackedBefore = new ArrayList<>();

        RunDispatcherTest.Delivery delivery = whileTheBrokerSays(attempt -> attempt == 3, ackedBefore);

        assertEquals(List.of(false, false, false), ackedBefore);
        assertTrue(delivery.acked);
        assertNull(delivery.nacked);
    }

    /** Neither acknowledged nor refused, so the next worker gets it, and the drain does not wait for the broker. */
    @Test
    void aDrainLeavesTheCommandToTheNextWorker() {
        List<Boolean> ackedBefore = new ArrayList<>();

        RunDispatcherTest.Delivery delivery = whileTheBrokerSays(attempt -> {
            b.dispatcher.hand.drain();
            return attempt > 1;
        }, ackedBefore);

        assertEquals(List.of(false), ackedBefore);
        assertFalse(delivery.acked);
        assertNull(delivery.nacked);
        assertTrue(b.dispatcher.hand.isEmpty());
    }

    @Test
    void aStopLeavesTheCommandToTheNextWorker() {
        List<Boolean> ackedBefore = new ArrayList<>();

        RunDispatcherTest.Delivery delivery = whileTheBrokerSays(attempt -> {
            b.worker.builds.registry.stop();
            return attempt > 1;
        }, ackedBefore);

        assertEquals(List.of(false), ackedBefore);
        assertFalse(delivery.acked);
        assertNull(delivery.nacked);
    }

    /** The stop cut the question to the store, so the answer would name too few hosts. */
    @Test
    void aStopDuringTheQuestionToTheStoreNamesNoPlace() throws SQLException {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(stored());
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        storeOf(b).whenAsked = b.worker.builds.registry::stop;

        RunDispatcherTest.Delivery delivery = b.gets(check);

        assertEquals(List.of(), b.worker.reported);
        assertFalse(delivery.acked);
        assertNull(delivery.nacked);
        assertFalse(claims.taken(check.runId(), slotOf(check)));
    }

    /** A silent store would take the time that the stop has for the work in hand. */
    @Test
    void aStoppingWorkerAsksAndAnswersNothing() throws SQLException {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(stored());
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        b.worker.builds.registry.stop();

        assertFalse(b.gets(check).acked);

        assertEquals(List.of(), b.worker.reported);
        assertEquals(0, storeOf(b).asked);
    }

    /** It is on no host. To send the command round would only hide that. */
    @Test
    void aReleasedBuildIsStillMissing() throws SQLException {
        storeOf(b).isConfirmed = false;
        for (String end : List.of("released_at=now()", "release_pending=true")) {
            RunCommand.ExecuteWorkRun build = fixture.waiting();
            execute("UPDATE runworker.work_run SET " + end + " WHERE run_id=?", build.runId());
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);

            b.gets(check);

            assertEquals("checkpoint_missing", b.worker.reasonOf(check));
            assertEquals(List.of(), givenBackBy(b));
        }
    }

    /** It needs no other build, so there is nothing to ask the database. */
    @Test
    void aFirstBuildAsksNothing() {
        b.stores.elsewhere.claims = null;
        b.stores.elsewhere.dataSource = null;
        RunCommand.ExecuteWorkRun first = fixture.command();
        RunCommand.VerifyWork empty = HeldBuildFixture.checkOf(first);

        assertTrue(b.stores.elsewhere.of(first).isEmpty());
        assertTrue(b.stores.elsewhere.of(new RunCommand.VerifyWork(empty.runId(), empty.work(), empty.attemptId(), empty.head(),
                List.of(), 60)).isEmpty());
    }
}
