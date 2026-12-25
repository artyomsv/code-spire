package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusMock;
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
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_partition=1", run));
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
    void beforeAnyWorkerHasAPartitionNoWorkerIsNamed() throws Exception {
        theRestIsElsewhere();
        statuses.keep(new RunWorkerStatus("TEST-a", "DOCKER", 1, 1, Instant.EPOCH, List.of(), List.of(), false));
        buildsWait(1);

        queue.pass();

        String run = heldCommands.getFirst().runId();
        RunTarget sentTo = targets.get(run);
        assertNull(sentTo.workerId());
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_partition=?", run, sentTo.partition()));
        assertNull(dispatchedTo(run));
    }

    /** The topic was made again with one partition, and the worker did not say anything since then. */
    @Test
    void aPartitionThatTheTopicLostIsNotUsed() throws Exception {
        theRestIsElsewhere();
        says(new RunTarget("TEST-a", 7));
        QuarkusMock.installMockForType(TestTopics.of(1), WorkTopic.class);
        buildsWait(1);

        queue.pass();

        String run = heldCommands.getFirst().runId();
        assertEquals(new RunTarget(null, 0), targets.get(run));
        assertNull(dispatchedTo(run));
    }

    /** Nothing was sent when the question ends without an answer, so the build is sent, once and by its key. */
    @Test
    void withNoAnswerOfTheBrokerTheBuildGoesByItsKeyOnce() throws Exception {
        theRestIsElsewhere();
        says(A);
        QuarkusMock.installMockForType(TestTopics.of(KnownPartitions.UNKNOWN), WorkTopic.class);
        buildsWait(1);

        queue.pass();
        queue.pass();

        assertEquals(1, heldCommands.size());
        String run = heldCommands.getFirst().runId();
        assertEquals(RunTarget.BY_KEY, targets.get(run));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_to IS NULL AND dispatched_partition IS NULL", run));
    }

    /** B got the partition of A after the first build was sent to it. The next build goes to A, which has nothing. */
    @Test
    void aBuildOnItsWayFollowsItsPartition() throws Exception {
        theRestIsElsewhere();
        says(A);
        buildsWait(2);
        queue.pass();
        assertEquals(A, targets.get(heldCommands.getFirst().runId()));
        says(new RunTarget("TEST-a", 2));
        says(new RunTarget("TEST-b", 0));

        queue.pass();

        assertEquals(new RunTarget("TEST-a", 2), targets.get(heldCommands.getLast().runId()));
        assertEquals(2, heldCommands.size());
    }

    /** A check that left its worker a day ago and is still open must not look like one that no worker took yet. */
    @Test
    void theRecordOfACheckStaysWhileTheCheckIsOpen() throws Exception {
        theRestIsElsewhere();
        says(A);
        buildsWait(1);
        queue.pass();
        checkpoint(heldCommands.getFirst());
        queue.pass();
        UUID check = verifies.getFirst().attemptId();
        says(A, check.toString());
        says(A);
        executeWith("UPDATE run_worker_hold SET seen_at=now()-interval '25 hours' WHERE worker_id='TEST-a'");

        says(A);
        assertEquals(1, count("SELECT count(*) FROM run_worker_hold WHERE worker_id='TEST-a' AND hold_id=?", check.toString()));

        executeWith("UPDATE work_verify_effect SET state='refused' WHERE attempt_id=?", check);
        says(A);
        assertEquals(0, count("SELECT count(*) FROM run_worker_hold WHERE worker_id='TEST-a' AND hold_id=?", check.toString()));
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
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND dispatched_to='TEST-a' AND dispatched_partition=0", check));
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
