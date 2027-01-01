package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** To which host the real queue sends the check of a finished build (artyomsv/code-spire#680). */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryTwoHostsIT extends FactoryQueueFixture {

    private static final RunTarget A = new RunTarget("TEST-a", 0);
    private static final RunTarget B = new RunTarget("TEST-b", 1);
    private static final String HOST_A = "docker:TEST-a";
    private static final String HOST_B = "docker:TEST-b";
    private static final String BUSY = "TEST-another";

    @Inject RunWorkerStatusConsumer statuses;
    @Inject FactoryRunProjection runs;

    private long sequence;

    private void says(RunTarget worker, String host, int slots, String... holds) {
        statuses.keep(new RunWorkerStatus(worker.workerId(), "TEST", slots, ++sequence, Instant.EPOCH,
                List.of(worker.partition()), List.of(holds), false, host));
    }

    /** A build made by worker A, the only one then. */
    private RunCommand.ExecuteWorkRun builtOnA(String host) throws Exception {
        says(A, host, 1);
        buildsWait(1);
        queue.pass();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        assertEquals(A, targets.get(build.runId()));
        return build;
    }

    private static RunResult.RunWorkReady ready(RunCommand.ExecuteWorkRun build, String place) {
        return new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withHeldIn(HeldIn.disk(null).at(place));
    }

    private RunTarget targetOfTheCheck() {
        return targets.get(verifies.getFirst().attemptId().toString());
    }

    @Test
    void theCheckOfADiskBuildGoesToItsHost() throws Exception {
        theRestIsElsewhere();
        RunCommand.ExecuteWorkRun build = builtOnA(HOST_A);
        says(A, HOST_A, 1, BUSY);
        says(B, HOST_B, 1);
        saga.on(ready(build, HOST_A));

        queue.pass();
        assertTrue(verifies.isEmpty(), "worker B cannot read it");

        buildsWait(1);
        queue.pass();
        assertEquals(B, targets.get(heldCommands.getLast().runId()), "and it does not hold back a new build");

        says(A, HOST_A, 1);
        queue.pass();
        assertEquals(A, targetOfTheCheck());
    }

    /** Only the pass of the queue starts the clock. Without it such work waits for ever. */
    @Test
    void thePassStartsTheClockOfWorkWhoseHostIsAway() throws Exception {
        theRestIsElsewhere();
        RunCommand.ExecuteWorkRun build = builtOnA(HOST_A);
        says(A, HOST_A, 0);
        says(B, HOST_B, 1);
        saga.on(ready(build, HOST_A));

        queue.pass();

        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE run_id=? AND state='pending' AND waits_for_host_since IS NOT NULL",
                build.runId()));
    }

    /** The name of the arm alone is what a run worker says when a build store has the build. */
    @Test
    void aStoredBuildIsCheckedByTheOtherHost() throws Exception {
        theRestIsElsewhere();
        RunCommand.ExecuteWorkRun build = builtOnA(HOST_A);
        says(A, HOST_A, 1, BUSY);
        says(B, HOST_B, 1);
        saga.on(ready(build, HostPlace.anyOf("DOCKER")));

        queue.pass();

        assertEquals(B, targetOfTheCheck());
    }

    @Test
    void aBuildOfTheOtherArmGoesBackToIt() throws Exception {
        theRestIsElsewhere();
        RunCommand.ExecuteWorkRun build = builtOnA("kubernetes:TEST-runs");
        says(A, "kubernetes:TEST-runs", 1, BUSY);
        says(B, HOST_B, 1);
        saga.on(ready(build, "kubernetes:TEST-runs"));

        queue.pass();
        assertTrue(verifies.isEmpty());

        says(A, "kubernetes:TEST-runs", 1);
        queue.pass();
        assertEquals(A, targetOfTheCheck());
    }

    /** An older run worker made it, and nobody ran the statement of the upgrade note. */
    @Test
    void aBuildWithNoPlaceGoesAnywhere() throws Exception {
        theRestIsElsewhere();
        RunCommand.ExecuteWorkRun build = builtOnA(HOST_A);
        says(A, HOST_A, 1, BUSY);
        says(B, HOST_B, 1);
        checkpoint(build);

        queue.pass();

        assertEquals(B, targetOfTheCheck());
    }

    /** The build is ready and its item did not go on yet. A new build must not take the last slot of its host. */
    @Test
    void theHostOfAFinishedBuildKeepsTheSlotForItsCheck() throws Exception {
        theRestIsElsewhere();
        RunCommand.ExecuteWorkRun build = builtOnA(HOST_A);
        says(A, HOST_A, 1);
        says(B, HOST_B, 1);

        runs.apply(ready(build, HOST_A));

        assertEquals(0, factorySlots.usage().free(SlotNeeds.of(HOST_A)));
        assertEquals(1, factorySlots.usage().free(SlotNeeds.of(HOST_B)));
        buildsWait(1);
        queue.pass();
        assertEquals(B, targets.get(heldCommands.getLast().runId()));
    }

    /** Both read the same counts before they claim. The second claim sees the first one's row. */
    @Test
    void twoOrchestratorsDoNotOverfillAHost() throws Exception {
        theRestIsElsewhere();
        says(A, HOST_A, 2);
        buildsWait(2);
        queue.pass();
        assertEquals(2, heldCommands.size());
        List.copyOf(heldCommands).forEach(build -> saga.on(ready(build, HOST_A)));
        says(A, HOST_A, 1);
        says(B, HOST_B, 1);
        UUID first = attempt(items.getFirst());
        UUID second = attempt(items.getLast());

        assertTrue(checks.dispatch(EffectDrain.turn(first).at(HOST_A)));
        assertThrows(NoRoomOnItsHost.class, () -> checks.dispatch(EffectDrain.turn(second).at(HOST_A)));

        assertEquals("pending", effect("work_verify_effect", second));
        assertEquals(A, targets.get(first.toString()));
    }
}
