package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.HostReports.HOST_A;
import static dev.codespire.orchestrator.work.HostReports.HOST_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The pass read that every host can read a build, and before the claim a run worker says that only one can. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryNarrowedPlaceIT extends FactoryQueueFixture {

    private static final RunTarget A = new RunTarget("TEST-a", 0);
    private static final RunTarget B = new RunTarget("TEST-b", 1);
    private static final String EVERY_HOST = HostPlace.anyOf("DOCKER");

    @Inject RunWorkerStatusConsumer statuses;

    private long sequence;

    private void says(RunTarget worker, String host, int slots, String... holds) {
        statuses.keep(new RunWorkerStatus(worker.workerId(), "TEST", slots, ++sequence, Instant.EPOCH,
                List.of(worker.partition()), List.of(holds), false, host));
    }

    /** @return the check of a build that every host could read, and that only host A can read now */
    private UUID aCheckOfANarrowedBuild() throws Exception {
        theRestIsElsewhere();
        says(A, HOST_A, 1);
        buildsWait(1);
        queue.pass();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withHeldIn(HeldIn.disk(null).at(EVERY_HOST)));
        saga.on(new RunWorkHeldElsewhere(build.runId(), build.work().buildAttemptId(), build.runId(), HOST_A, null).inOrder(1L));
        return attempt(items.getFirst());
    }

    @Test
    void theClaimAsksForTheHostOfNow() throws Exception {
        UUID check = aCheckOfANarrowedBuild();
        says(A, HOST_A, 1, "TEST-another");
        says(B, HOST_B, 1);

        assertThrows(NoRoomOnItsHost.class, () -> checks.dispatch(EffectDrain.turn(check).at(EVERY_HOST)));

        assertEquals("pending", effect("work_verify_effect", check));
        assertTrue(verifies.isEmpty());
    }

    @Test
    void theCheckGoesToTheHostOfNowAlthoughTheOtherHasMoreRoom() throws Exception {
        UUID check = aCheckOfANarrowedBuild();
        says(A, HOST_A, 1);
        says(B, HOST_B, 5);

        assertTrue(checks.dispatch(EffectDrain.turn(check).at(EVERY_HOST)));

        assertEquals(A, targets.get(check.toString()));
    }
}
