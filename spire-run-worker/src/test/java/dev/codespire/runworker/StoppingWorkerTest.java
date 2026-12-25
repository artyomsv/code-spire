package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The two work consumers when the worker begins to stop (artyomsv/code-spire#668): nothing more is claimed, and what
 * works then is left to the next worker, whatever its wait answered. {@link WorkerStopCase} proves the same through the
 * real pools; here is where in the work the stop comes.
 */
@QuarkusTest
class StoppingWorkerTest extends HeldBuildCase {

    private void stops() {
        fixture.builds.registry.stop();
    }

    private boolean isClaimed(String runId, String slot) {
        return claims.taken(runId, slot);
    }

    @Test
    void aStoppingWorkerClaimsNoBuild() {
        RunCommand.ExecuteWorkRun build = fixture.command();
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(new ArrayList<>());
        stops();

        fixture.builds.execute(delivery.of(build), build).toCompletableFuture().join();

        assertFalse(delivery.acked, "the broker must give it to the next worker");
        assertFalse(isClaimed(build.runId(), RunDispatcher.EXECUTE_SLOT));
        assertTrue(runs.find(build.runId()).isEmpty());
    }

    @Test
    void aStoppingWorkerClaimsNoCheck() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(new ArrayList<>());
        stops();

        fixture.checks.execute(delivery.of(check), check).toCompletableFuture().join();

        assertFalse(delivery.acked, "the broker must give it to the next worker");
        assertFalse(isClaimed(check.runId(), WorkVerifyStore.slot(check.attemptId())));
        assertEquals(List.of(), fixture.events);
    }

    @Test
    void aBuildThatAnswersDuringTheStopIsNotRecorded() {
        RunCommand.ExecuteWorkRun build = fixture.command();
        launches(() -> HeldBuildFixture.ready(build));

        fixture.build(build);

        assertLeftBuilding(build);
    }

    @Test
    void aBuildThatFailsDuringTheStopIsNotRecorded() {
        RunCommand.ExecuteWorkRun build = fixture.command();
        launches(() -> {
            throw new IllegalStateException("TEST interrupted");
        });

        fixture.build(build);

        assertLeftBuilding(build);
    }

    /** The worker begins to stop while this launch works, and then the launch answers. */
    private void launches(java.util.function.Supplier<RunResult> answer) {
        fixture.builds.launcher = new RunLauncher() {
            @Override
            public RunResult launchHeld(RunCommand.ExecuteWorkRun build, RunObserver observer, Consumer<RunUnitSpec> saved) {
                saved.accept(HeldBuildFixture.unit(build.runId()));
                stops();
                return answer.get();
            }
        };
    }

    private void assertLeftBuilding(RunCommand.ExecuteWorkRun build) {
        fixture.builds.recover();

        assertEquals("building", rowOf(build).state());
        assertNull(rowOf(build).terminal());
        assertTrue(fixture.reported.stream().noneMatch(result -> result.runId().equals(build.runId())),
                fixture.reported.toString());
        assertFalse(leases.find(build.runId()).orElseThrow().preserved(), "its lease must age for the watchdog");
    }

    @Test
    void aCheckThatEndsDuringTheStopIsNeitherRecordedNorRemoved() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(check);

        stops();
        fixture.runtime.live.get(check.attemptId()).countDown();
        checking.get(30, TimeUnit.SECONDS);

        assertLeftRunning(check);
        assertEquals(List.of(), fixture.runtime.removals);
    }

    /** The wait for an older check of the same build can be minutes. */
    @Test
    void aRetryThatWaitedForACheckIsNotLaunchedAfterTheStop() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        leavesSomethingBehind(held);
        fixture.runtime.removalFails = false;
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        fixture.runtime.duringRemoval = attempt -> stops();

        fixture.build(retry);

        assertLeftBuilding(retry);
        assertTrue(fixture.events.stream().noneMatch(event -> event.startsWith("launched")), fixture.events.toString());
    }

    @Test
    void aCheckThatWaitedForAnOlderOneIsNotStartedAfterTheStop() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        leavesSomethingBehind(held);
        fixture.runtime.removalFails = false;
        fixture.runtime.duringRemoval = attempt -> stops();

        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.check(check);

        assertEquals(1, fixture.events.stream().filter("check started"::equals).count(), fixture.events.toString());
        assertLeftRunning(check);
    }

    /** Only the next worker may end it: this one still counts it as its own. It gave the row up, so the next one waits for nothing. */
    private void assertLeftRunning(RunCommand.VerifyWork check) {
        fixture.checks.recover();

        assertNull(fixture.checked.get(check.attemptId()), "the next worker reports this check");
        assertFalse(verifies.isMine(check.attemptId()), "the stopped worker gave it up");
        assertTrue(verifies.endable(RuntimeType.DOCKER, Set.of()).stream().anyMatch(row -> row.attemptId().equals(check.attemptId())));
    }

    /** The last look at the build's row and its cancel is a wait too, and the arm prepares with a credential next. */
    @Test
    void aCheckIsNotStartedWhenTheStopComesDuringItsLastLook() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        fixture.checks.claims = new RunClaimStore() {
            private int looks;

            @Override
            public boolean taken(String runId, String slot) {
                if (++looks == 2) {
                    stops();
                }
                return false;
            }
        };

        fixture.check(check);

        assertEquals(List.of(), fixture.events);
        assertLeftRunning(check);
    }

    /** An interrupted removal says that it failed, so what it leaves is not this worker's to judge. */
    @Test
    void aCheckWhoseRemovalTheStopInterruptedIsNotRecorded() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        fixture.runtime.passes.add(check.attemptId());
        fixture.runtime.removalFails = true;
        fixture.runtime.duringRemoval = attempt -> stops();

        fixture.check(check);

        assertLeftRunning(check);
    }

    /** The other slot leaves its check with a running row, so the wait for that row would remove it again and again. */
    @Test
    void theWaitForARunningCheckEndsWithTheStop() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        startsChecking(HeldBuildFixture.checkOf(held));
        fixture.runtime.removalFails = true;
        fixture.runtime.duringRemoval = attempt -> {
            if (fixture.runtime.removals.size() == 2) {
                stops();
            }
        };
        limit = Duration.ofSeconds(2);

        assertFalse(users.endChecks(held.runId(), limit));

        assertEquals(2, fixture.runtime.removals.size());
    }

    @Test
    void aStoppingWorkerRemovesNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));
        stops();

        assertFalse(users.endChecks(held.runId(), Duration.ofSeconds(2)));

        assertEquals(List.of(), fixture.runtime.removals);
    }

    /** An interrupted removal may have left something, so it is not recorded and the next worker does it again. */
    @Test
    void aRemovalThatTheStopReachedStaysOwed() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = leavesSomethingBehind(held);
        fixture.runtime.removalFails = false;
        fixture.runtime.duringRemoval = attempt -> stops();

        fixture.builds.publish(HeldBuildFixture.permitOf(held));

        assertEquals(List.of(check.attemptId()), owedChecks(held));
        assertEquals("ready", rowOf(held).state(), "the permit is not claimed");
    }

    /** Between the claim of a permit and its publisher are the wait for the checks and the read of the row. */
    @Test
    void aClaimedPermitStartsNoPublisherAfterTheStop() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.builds.successors = new HeldUnitSuccessors() {
            @Override
            public RunUnitSpec publication(RunUnitSpec unit, RunCommand.ExecuteWorkRun original,
                    RunCommand.PublishWorkRun request) {
                stops();
                return unit;
            }
        };

        fixture.builds.publish(HeldBuildFixture.permitOf(held));

        assertEquals(List.of(), fixture.events);
        assertEquals("publishing", rowOf(held).state(), "the next worker observes the claimed publication");
    }

    /** The kept work of a replaced build is removed after its check, and that check's end can take minutes too. */
    @Test
    void aReplacedBuildIsNotRemovedAfterTheStop() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        leavesSomethingBehind(held);
        assertTrue(runs.retire(held.runId(), superseded(held)));
        fixture.runtime.removalFails = false;
        fixture.runtime.duringRemoval = attempt -> stops();

        fixture.builds.recover();

        assertEquals(List.of("check started", "check removed"), fixture.events, "the removal stays owed");
    }

    /** With no check in its way there is no wait that a stop could end. */
    @Test
    void aReplacedBuildWithNoCheckIsNotRemovedByAStoppingWorker() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(runs.retire(held.runId(), superseded(held)));
        stops();

        fixture.builds.recover();

        assertEquals(List.of(), fixture.events, "the removal stays owed");
    }

    @Test
    void aPublicationThatEndsDuringTheStopIsLeftToBeObservedAgain() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.runtime.duringPublication = this::stops;

        fixture.builds.publish(HeldBuildFixture.permitOf(held));

        assertEquals("publishing", rowOf(held).state());
        assertNull(rowOf(held).terminal());
        assertEquals(List.of("published with 0 checks"), fixture.events, "the work was removed");
        assertTrue(fixture.builds.registry.isExecuting(held.runId()), "this process's own recovery must pass it by");
    }
}
