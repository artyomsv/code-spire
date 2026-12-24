package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** To which worker the real queue sends its work, with what each worker says of itself (artyomsv/code-spire#679). */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryPlacementIT extends FactoryQueueFixture {

    private static final RunTarget A = new RunTarget("TEST-a", 0);
    private static final RunTarget B = new RunTarget("TEST-b", 1);

    @Inject RunWorkerStatusConsumer statuses;

    private long sequence;

    /** One slot each, and one partition, so the target is known. */
    private void says(RunTarget worker, String... holds) {
        statuses.keep(new RunWorkerStatus(worker.workerId(), "DOCKER", 1, ++sequence, Instant.EPOCH,
                List.of(worker.partition()), List.of(holds), false));
    }

    /** What other tests left open is in the list of a worker that takes no more work, so it takes no slot from these two. */
    private void theRestIsElsewhere() throws SQLException {
        executeWith("DELETE FROM run_worker");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions) VALUES ('TEST-rest','DOCKER',0,1,now(),'{}')");
        executeWith("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) SELECT 'TEST-rest',run_id,true,now() FROM factory_run"
                + " UNION SELECT 'TEST-rest',attempt_id::text,true,now() FROM work_verify_effect");
    }

    private String dispatchedTo(String run) throws SQLException {
        for (String worker : List.of(A.workerId(), B.workerId())) {
            if (count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_to=?", run, worker) == 1) {
                return worker;
            }
        }
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_to IS NULL", run));
        return null;
    }

    @Test
    void aBuildGoesToTheWorkerWithAFreeSlot() throws Exception {
        theRestIsElsewhere();
        says(A, "TEST-1");
        says(B);
        buildsWait(1);

        queue.pass();

        String run = heldCommands.getFirst().runId();
        assertEquals(B, targets.get(run));
        assertEquals("TEST-b", dispatchedTo(run));
    }

    @Test
    void withBothWorkersFullNothingIsSent() throws Exception {
        theRestIsElsewhere();
        says(A, "TEST-1");
        says(B, "TEST-2");
        buildsWait(1);

        assertThrows(NoFreeSlot.class, () -> builds.dispatch(EffectDrain.turn(attempt(items.getFirst()))));

        assertEquals("pending", effect("work_run_effect", attempt(items.getFirst())));
    }

    /** The second claim must see where the first one went, before any worker lists it. */
    @Test
    void twoBuildsGoToTwoWorkersAndTheThirdWaits() throws Exception {
        theRestIsElsewhere();
        says(A);
        says(B);
        buildsWait(3);

        queue.pass();

        assertEquals(2, heldCommands.size());
        assertEquals(Set.of(A, B), new HashSet<>(targets.values()));
        queue.pass();
        assertEquals(2, heldCommands.size());
    }

    @Test
    void aWorkerThatIsSilentGetsNothing() throws Exception {
        theRestIsElsewhere();
        says(A);
        says(B);
        executeWith("UPDATE run_worker SET seen_at=now()-interval '91 seconds' WHERE worker_id='TEST-a'");
        buildsWait(2);

        queue.pass();

        assertEquals(1, heldCommands.size());
        assertEquals(B, targets.get(heldCommands.getFirst().runId()));
    }

    @Test
    void beforeAnyWorkerHasAPartitionTheKeyDecides() throws Exception {
        theRestIsElsewhere();
        statuses.keep(new RunWorkerStatus("TEST-a", "DOCKER", 1, 1, Instant.EPOCH, List.of(), List.of(), false));
        buildsWait(1);

        queue.pass();

        String run = heldCommands.getFirst().runId();
        assertEquals(RunTarget.BY_KEY, targets.get(run));
        assertNull(dispatchedTo(run));
    }

    /** One slot in all: the worker says that the build left it, and the result is still on its way. */
    @Test
    void noNewBuildTakesTheSlotOfACheckWhoseBuildLeftItsWorker() throws Exception {
        theRestIsElsewhere();
        says(A);
        buildsWait(2);
        queue.pass();
        RunCommand.ExecuteWorkRun build = heldCommands.getFirst();
        says(A, build.runId());
        says(A);

        queue.pass();
        assertEquals(1, heldCommands.size(), "its check comes next");

        checkpoint(build);
        queue.pass();
        assertEquals(1, heldCommands.size());
        UUID check = verifies.getFirst().attemptId();
        assertEquals(A, targets.get(check.toString()));
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND dispatched_to='TEST-a'", check));
    }

    @Test
    void theCheckOfABuildMayGoToAnotherWorker() throws Exception {
        theRestIsElsewhere();
        says(A);
        buildsWait(1);
        queue.pass();
        RunCommand.ExecuteWorkRun build = heldCommands.getFirst();
        says(A, "TEST-another");
        says(B);

        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        queue.pass();

        assertEquals(B, targets.get(verifies.getFirst().attemptId().toString()));
        assertEquals(A, targets.get(build.runId()));
        assertEquals(0, factorySlots.usage().free());
    }
}
